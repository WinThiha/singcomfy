(function () {
    'use strict';
    if (window.__singcomfyDspInstalled) return;
    window.__singcomfyDspInstalled = true;

    const WORKLET_PATH = '/__singcomfy_worklet_v1.js';
    const EQ_FREQS = [45, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 12000];

    let fxConfig = {
        pitchSemitones: 0,
        tempo: 1,
        vocalRemoval: 0,
        eqEnabled: true,
        eqGains: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
        gainDb: 0,
        balance: 0,
        bypass: false,
    };

    let loopA = null;
    let loopB = null;
    let audioCtx = null;
    let workletStatus = 'idle'; // idle | loading | worklet | fallback | failed
    let lastCorsBlocked = false;
    let replyProxy = null;
    let primaryMedia = null;
    let lastReportMs = 0;
    let loopRafId = 0;

    const attached = new WeakMap();
    const pendingElements = new Set();

    // Shared in-memory WSOLA fallback processor when strict CSP blocks AudioWorklet module loading.
    function createFallbackShifter() {
        const RING = 8192;
        const MASK = RING - 1;
        const W = 2048;
        const INV_W = 1 / W;
        const SEARCH = 256;
        const CORR = 64;
        const STEP = 4;
        const TWO_PI = 2 * Math.PI;
        const HEADROOM = SEARCH + 64;

        const bufL = new Float32Array(RING);
        const bufR = new Float32Array(RING);
        let writeIdx = 0;
        let phase1 = 0;
        let phase2 = 0.5;
        let delay1 = HEADROOM;
        let delay2 = HEADROOM;

        function mono(offset) {
            const idx = (writeIdx - offset + RING + RING) & MASK;
            return bufL[idx] + bufR[idx];
        }

        function corrScore(refD, candD) {
            let s = 0;
            for (let i = 0; i < CORR; i += 2) {
                s += mono(refD - i) * mono(candD - i);
            }
            return s;
        }

        function pickDelay(refD, nomD) {
            let bestD = 0;
            let bestS = -Infinity;
            for (let d = -SEARCH; d <= SEARCH; d += STEP) {
                const s = corrScore(refD, nomD + d);
                if (s > bestS) { bestS = s; bestD = d; }
            }
            let fineD = bestD;
            for (let d = Math.max(-SEARCH, bestD - STEP); d <= Math.min(SEARCH, bestD + STEP); d++) {
                const s = corrScore(refD, nomD + d);
                if (s > bestS) { bestS = s; fineD = d; }
            }
            return nomD + fineD;
        }

        function read(buf, delay) {
            const raw = writeIdx - delay;
            const b = Math.floor(raw);
            const f = raw - b;
            const i0 = (b + RING + RING) & MASK;
            const i1 = (i0 + 1) & MASK;
            return buf[i0] + f * (buf[i1] - buf[i0]);
        }

        return function processBlock(inL, inR, outL, outR, ratio, bypass) {
            const len = outL.length;
            const skip = bypass || Math.abs(ratio - 1.0) < 0.0005;
            if (skip) {
                for (let i = 0; i < len; i++) {
                    bufL[writeIdx] = inL[i];
                    bufR[writeIdx] = inR[i];
                    writeIdx = (writeIdx + 1) & MASK;
                    outL[i] = inL[i];
                    outR[i] = inR[i];
                }
                delay1 = HEADROOM;
                delay2 = HEADROOM;
                return;
            }
            const dDelay = 1.0 - ratio;
            const nom = HEADROOM + (ratio > 1.0 ? Math.ceil(W * (ratio - 1.0)) : 0);
            for (let i = 0; i < len; i++) {
                bufL[writeIdx] = inL[i];
                bufR[writeIdx] = inR[i];
                writeIdx = (writeIdx + 1) & MASK;

                phase1 += INV_W;
                if (phase1 >= 1.0) { phase1 -= 1.0; delay1 = pickDelay(Math.round(delay2), nom); }
                phase2 += INV_W;
                if (phase2 >= 1.0) { phase2 -= 1.0; delay2 = pickDelay(Math.round(delay1), nom); }

                const w1 = 0.5 * (1.0 - Math.cos(TWO_PI * phase1));
                const w2 = 1.0 - w1;
                outL[i] = w1 * read(bufL, delay1) + w2 * read(bufL, delay2);
                outR[i] = w1 * read(bufR, delay1) + w2 * read(bufR, delay2);

                delay1 += dDelay;
                delay2 += dDelay;
                if (delay1 < 32 || delay1 > RING - 64) delay1 = nom;
                if (delay2 < 32 || delay2 > RING - 64) delay2 = nom;
            }
        };
    }

    function computePitchRatio() {
        return Math.pow(2, (fxConfig.pitchSemitones || 0) / 12);
    }

    function createWorkletScriptUrl() {
        const rawUrl = new URL(WORKLET_PATH, location.origin).toString();
        try {
            if (window.trustedTypes && typeof window.trustedTypes.createPolicy === 'function') {
                const policy = window.trustedTypes.createPolicy('singcomfy-dsp', {
                    createScriptURL: (input) => {
                        const parsed = new URL(input, location.href);
                        if (parsed.origin === location.origin && parsed.pathname === WORKLET_PATH) {
                            return parsed.toString();
                        }
                        throw new TypeError('Untrusted AudioWorklet module URL');
                    },
                });
                return policy.createScriptURL(rawUrl);
            }
        } catch (_) {
            // Host CSP policy may disallow custom policy names; try default policy or raw URL.
            try {
                if (window.trustedTypes && window.trustedTypes.defaultPolicy) {
                    return window.trustedTypes.defaultPolicy.createScriptURL(rawUrl);
                }
            } catch (_) {
                // Fall through; addModule failure will trigger ScriptProcessor fallback.
            }
        }
        return rawUrl;
    }

    function ensureAudioContext() {
        if (audioCtx) return audioCtx;
        const Ctor = window.AudioContext || window.webkitAudioContext;
        if (!Ctor) {
            workletStatus = 'failed';
            return null;
        }
        try {
            audioCtx = new Ctor({ latencyHint: 'playback' });
        } catch (_) {
            audioCtx = new Ctor();
        }
        if (audioCtx.audioWorklet && typeof audioCtx.audioWorklet.addModule === 'function') {
            workletStatus = 'loading';
            const modUrl = createWorkletScriptUrl();
            audioCtx.audioWorklet.addModule(modUrl).then(() => {
                workletStatus = 'worklet';
                upgradeAttachedGraphsToWorklet();
                applyAllFx();
                postState(true);
            }).catch(() => {
                workletStatus = 'fallback';
                upgradeAttachedGraphsToFallback();
                applyAllFx();
                postState(true);
            });
        } else {
            workletStatus = 'fallback';
        }
        return audioCtx;
    }

    function resumeAudioContext() {
        if (!audioCtx) return;
        if (audioCtx.state === 'suspended') {
            audioCtx.resume().catch(() => {});
        }
    }

    function canTapElement(el) {
        const src = el.currentSrc || el.getAttribute('src') || '';
        if (!src) return null; // Not ready yet
        if (src.startsWith('blob:') || src.startsWith('data:')) return true;
        try {
            const parsed = new URL(src, location.href);
            if (parsed.origin === location.origin) return true;
        } catch (_) {
            return false;
        }
        const cors = (el.crossOrigin || '').toLowerCase();
        return cors === 'anonymous' || cors === 'use-credentials';
    }

    function buildGraph(ctx, el) {
        const source = ctx.createMediaElementSource(el);
        const inputBus = ctx.createGain();
        inputBus.channelCount = 2;
        inputBus.channelCountMode = 'explicit';
        inputBus.channelInterpretation = 'speakers';

        const splitter = ctx.createChannelSplitter(2);
        const lToMid = ctx.createGain();
        const rToMid = ctx.createGain();
        lToMid.gain.value = 0.5;
        rToMid.gain.value = 0.5;

        const lToSide = ctx.createGain();
        const rToSide = ctx.createGain();
        lToSide.gain.value = 0.5;
        rToSide.gain.value = -0.5;

        const midBus = ctx.createGain();
        const sideBus = ctx.createGain();

        const midLp = ctx.createBiquadFilter();
        midLp.type = 'lowpass';
        midLp.frequency.value = 160;
        midLp.Q.value = Math.SQRT1_2;

        const midDryGain = ctx.createGain();
        const midLpGain = ctx.createGain();
        const sideToL = ctx.createGain();
        const sideToR = ctx.createGain();
        const merger = ctx.createChannelMerger(2);

        const pitchDryGain = ctx.createGain();
        const pitchWetGain = ctx.createGain();
        pitchDryGain.gain.value = 1;
        pitchWetGain.gain.value = 0;
        const pitchOutBus = ctx.createGain();

        const eqFilters = EQ_FREQS.map((freq, idx) => {
            const bq = ctx.createBiquadFilter();
            if (idx === 0) bq.type = 'lowshelf';
            else if (idx === 9) bq.type = 'highshelf';
            else {
                bq.type = 'peaking';
                bq.Q.value = 1.2;
            }
            bq.frequency.value = freq;
            bq.gain.value = 0;
            return bq;
        });

        const panner = typeof ctx.createStereoPanner === 'function' ? ctx.createStereoPanner() : null;
        const masterGain = ctx.createGain();
        const limiter = ctx.createDynamicsCompressor();
        limiter.threshold.value = -1.0;
        limiter.knee.value = 3.0;
        limiter.ratio.value = 20.0;
        limiter.attack.value = 0.002;
        limiter.release.value = 0.15;

        source.connect(inputBus);
        inputBus.connect(splitter);

        splitter.connect(lToMid, 0);
        splitter.connect(rToMid, 1);
        lToMid.connect(midBus);
        rToMid.connect(midBus);

        splitter.connect(lToSide, 0);
        splitter.connect(rToSide, 1);
        lToSide.connect(sideBus);
        rToSide.connect(sideBus);

        midBus.connect(midDryGain);
        midBus.connect(midLp);
        midLp.connect(midLpGain);
        midDryGain.connect(merger, 0, 0);
        midDryGain.connect(merger, 0, 1);
        midLpGain.connect(merger, 0, 0);
        midLpGain.connect(merger, 0, 1);

        sideBus.connect(sideToL);
        sideBus.connect(sideToR);
        sideToL.connect(merger, 0, 0);
        sideToR.connect(merger, 0, 1);

        merger.connect(pitchDryGain);
        pitchDryGain.connect(pitchOutBus);

        let chainHead = pitchOutBus;
        for (const bq of eqFilters) {
            chainHead.connect(bq);
            chainHead = bq;
        }
        if (panner) {
            chainHead.connect(panner);
            chainHead = panner;
        }
        chainHead.connect(masterGain);
        masterGain.connect(limiter);
        limiter.connect(ctx.destination);

        const graph = {
            el,
            ctx,
            midDryGain,
            midLpGain,
            sideToL,
            sideToR,
            merger,
            pitchDryGain,
            pitchWetGain,
            pitchOutBus,
            eqFilters,
            panner,
            masterGain,
            workletNode: null,
            scriptNode: null,
        };

        if (workletStatus === 'worklet') attachWorkletNode(graph);
        else if (workletStatus === 'fallback') attachFallbackNode(graph);

        return graph;
    }

    function attachWorkletNode(graph) {
        if (graph.workletNode || !window.AudioWorkletNode) return;
        try {
            const node = new AudioWorkletNode(graph.ctx, 'singcomfy-pitch', {
                numberOfInputs: 1,
                numberOfOutputs: 1,
                outputChannelCount: [2],
            });
            if (graph.scriptNode) {
                try { graph.merger.disconnect(graph.scriptNode); } catch (_) {}
                try { graph.scriptNode.disconnect(); } catch (_) {}
                graph.scriptNode = null;
            }
            graph.merger.connect(node);
            node.connect(graph.pitchWetGain);
            graph.pitchWetGain.connect(graph.pitchOutBus);
            graph.workletNode = node;
        } catch (_) {
            workletStatus = 'fallback';
            attachFallbackNode(graph);
        }
    }

    function attachFallbackNode(graph) {
        if (graph.scriptNode || graph.workletNode) return;
        if (typeof graph.ctx.createScriptProcessor !== 'function') {
            workletStatus = 'failed';
            return;
        }
        const proc = graph.ctx.createScriptProcessor(2048, 2, 2);
        const shifter = createFallbackShifter();
        proc.onaudioprocess = (ev) => {
            const inBuf = ev.inputBuffer;
            const outBuf = ev.outputBuffer;
            const inL = inBuf.getChannelData(0);
            const inR = inBuf.numberOfChannels > 1 ? inBuf.getChannelData(1) : inL;
            const outL = outBuf.getChannelData(0);
            const outR = outBuf.numberOfChannels > 1 ? outBuf.getChannelData(1) : outL;
            const bypass = !!fxConfig.bypass;
            shifter(inL, inR, outL, outR, computePitchRatio(), bypass);
        };
        graph.merger.connect(proc);
        proc.connect(graph.pitchWetGain);
        graph.pitchWetGain.connect(graph.pitchOutBus);
        graph.scriptNode = proc;
    }

    const activeGraphs = new Set();

    function upgradeAttachedGraphsToWorklet() {
        for (const g of activeGraphs) {
            attachWorkletNode(g);
        }
    }

    function upgradeAttachedGraphsToFallback() {
        for (const g of activeGraphs) {
            attachFallbackNode(g);
        }
    }

    function setAudioParam(param, value, ctx) {
        if (!param) return;
        if (ctx.state === 'running') {
            param.setTargetAtTime(value, ctx.currentTime, 0.015);
        } else {
            param.value = value;
        }
    }

    function applyFxToGraph(g) {
        const ctx = g.ctx;
        const bypass = !!fxConfig.bypass;
        const vocal = bypass ? 0 : Math.min(1, Math.max(0, fxConfig.vocalRemoval || 0));
        const semis = bypass ? 0 : (fxConfig.pitchSemitones || 0);
        const eqOn = !bypass && !!fxConfig.eqEnabled;
        const gains = Array.isArray(fxConfig.eqGains) ? fxConfig.eqGains : [];
        const db = bypass ? 0 : (fxConfig.gainDb || 0);
        const bal = bypass ? 0 : Math.min(1, Math.max(-1, fxConfig.balance || 0));

        setAudioParam(g.midDryGain.gain, 1 - vocal, ctx);
        setAudioParam(g.midLpGain.gain, vocal, ctx);
        const sideGain = 1 + 0.6 * vocal;
        setAudioParam(g.sideToL.gain, sideGain, ctx);
        setAudioParam(g.sideToR.gain, -sideGain, ctx);

        const hasPitchShift = Math.abs(semis) >= 0.01 && (g.workletNode !== null || g.scriptNode !== null);
        setAudioParam(g.pitchDryGain.gain, hasPitchShift ? 0 : 1, ctx);
        setAudioParam(g.pitchWetGain.gain, hasPitchShift ? 1 : 0, ctx);

        if (g.workletNode) {
            g.workletNode.port.postMessage({
                pitchRatio: computePitchRatio(),
                bypass: !hasPitchShift,
            });
        }

        for (let i = 0; i < g.eqFilters.length; i++) {
            const targetGain = eqOn ? (Number(gains[i]) || 0) : 0;
            setAudioParam(g.eqFilters[i].gain, targetGain, ctx);
        }

        if (g.panner) {
            setAudioParam(g.panner.pan, bal, ctx);
        }
        setAudioParam(g.masterGain.gain, Math.pow(10, db / 20), ctx);
    }

    function applyPlaybackTempo(el) {
        if (!el) return;
        const target = fxConfig.bypass ? 1.0 : Math.min(1.5, Math.max(0.5, fxConfig.tempo || 1.0));
        if ('preservesPitch' in el) el.preservesPitch = true;
        else if ('webkitPreservesPitch' in el) el.webkitPreservesPitch = true;
        else if ('mozPreservesPitch' in el) el.mozPreservesPitch = true;
        if (Math.abs(el.playbackRate - target) > 0.001) {
            try { el.playbackRate = target; } catch (_) {}
        }
    }

    function applyAllFx() {
        for (const g of activeGraphs) {
            applyFxToGraph(g);
        }
        const media = pickPrimaryMedia();
        if (media) applyPlaybackTempo(media);
    }

    function tryTapElement(el) {
        if (!el || !(el instanceof HTMLMediaElement)) return;
        const prev = attached.get(el);
        if (prev && prev.graph) return;

        const tappable = canTapElement(el);
        if (tappable === null) {
            pendingElements.add(el);
            return;
        }
        pendingElements.delete(el);
        if (!tappable) {
            lastCorsBlocked = true;
            attached.set(el, { corsBlocked: true });
            applyPlaybackTempo(el);
            return;
        }

        const ctx = ensureAudioContext();
        if (!ctx) {
            attached.set(el, { corsBlocked: false });
            return;
        }
        try {
            const graph = buildGraph(ctx, el);
            activeGraphs.add(graph);
            attached.set(el, { graph, corsBlocked: false });
            lastCorsBlocked = false;
            applyFxToGraph(graph);
            applyPlaybackTempo(el);
            resumeAudioContext();
        } catch (_) {
            attached.set(el, { corsBlocked: true });
            lastCorsBlocked = true;
        }
    }

    function scanMediaElements() {
        const list = document.querySelectorAll('video, audio');
        for (const el of list) {
            if (!attached.has(el) || pendingElements.has(el)) {
                tryTapElement(el);
            }
        }
    }

    function pickPrimaryMedia() {
        if (primaryMedia && document.contains(primaryMedia) && !primaryMedia.ended) {
            if (!primaryMedia.paused) return primaryMedia;
        }
        const list = document.querySelectorAll('video, audio');
        let best = null;
        for (const el of list) {
            if (!el.paused && !el.ended) {
                primaryMedia = el;
                return el;
            }
            if (!best && (el.currentSrc || Number.isFinite(el.duration))) {
                best = el;
            }
        }
        if (best) primaryMedia = best;
        return primaryMedia && document.contains(primaryMedia) ? primaryMedia : best;
    }

    function checkAbLoop() {
        const el = pickPrimaryMedia();
        if (!el || el.paused || loopA === null || loopB === null || loopB <= loopA) {
            loopRafId = 0;
            return;
        }
        if (el.currentTime >= loopB) {
            el.currentTime = loopA;
        }
        loopRafId = requestAnimationFrame(checkAbLoop);
    }

    function syncLoopWatcher() {
        if (loopRafId) {
            cancelAnimationFrame(loopRafId);
            loopRafId = 0;
        }
        const el = pickPrimaryMedia();
        if (el && !el.paused && loopA !== null && loopB !== null && loopB > loopA) {
            loopRafId = requestAnimationFrame(checkAbLoop);
        }
    }

    function currentDspMode() {
        if (fxConfig.bypass) return 'live_fx';
        const el = pickPrimaryMedia();
        if (!el) return 'idle';
        const info = attached.get(el);
        if (info && info.corsBlocked) return 'cors_unsupported';
        if (lastCorsBlocked && (!info || !info.graph)) return 'cors_unsupported';
        if (info && info.graph) {
            if (workletStatus === 'worklet') return 'worklet';
            if (workletStatus === 'fallback') return 'fallback';
            if (workletStatus === 'loading') return 'loading';
            return 'web_basic';
        }
        return workletStatus === 'failed' ? 'unsupported' : 'idle';
    }

    function postState(force) {
        const now = Date.now();
        if (!force && now - lastReportMs < 250) return;
        lastReportMs = now;
        const bridge = window.SingComfyBridge;
        if (!bridge || typeof bridge.postMessage !== 'function') return;

        const el = pickPrimaryMedia();
        const dur = el && Number.isFinite(el.duration) ? el.duration : 0;
        const cur = el && Number.isFinite(el.currentTime) ? el.currentTime : 0;
        const payload = {
            type: 'state',
            playing: !!(el && !el.paused && !el.ended),
            paused: !!(el && el.paused),
            hasMedia: !!el,
            title: document.title || '',
            url: location.href || '',
            currentTime: cur,
            duration: dur,
            dspMode: currentDspMode(),
        };
        try {
            bridge.postMessage(JSON.stringify(payload));
        } catch (_) {}
    }

    function onMediaEvent(ev) {
        const el = ev.target;
        if (!(el instanceof HTMLMediaElement)) return;
        if (ev.type === 'play' || ev.type === 'playing') {
            primaryMedia = el;
            resumeAudioContext();
        }
        tryTapElement(el);
        applyPlaybackTempo(el);
        if (ev.type === 'play' || ev.type === 'playing' || ev.type === 'pause' || ev.type === 'ended') {
            syncLoopWatcher();
            postState(true);
        } else if (ev.type === 'timeupdate') {
            if (loopA !== null && loopB !== null && loopB > loopA && !el.paused && el.currentTime >= loopB) {
                el.currentTime = loopA;
            }
            postState(false);
        } else {
            postState(false);
        }
    }

    for (const evt of ['play', 'playing', 'pause', 'ended', 'loadedmetadata', 'durationchange', 'timeupdate']) {
        document.addEventListener(evt, onMediaEvent, true);
    }

    document.addEventListener('pointerdown', resumeAudioContext, { capture: true, passive: true });
    window.addEventListener('yt-navigate-finish', () => {
        scanMediaElements();
        postState(true);
    });
    window.addEventListener('popstate', () => {
        scanMediaElements();
        postState(true);
    });

    function observeDom() {
        const target = document.documentElement || document;
        if (!target || typeof MutationObserver !== 'function') return;
        let timer = 0;
        const mo = new MutationObserver(() => {
            if (timer) return;
            timer = setTimeout(() => {
                timer = 0;
                scanMediaElements();
                postState(false);
            }, 150);
        });
        mo.observe(target, { childList: true, subtree: true });
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', () => {
            observeDom();
            scanMediaElements();
            postState(true);
        });
    } else {
        observeDom();
        scanMediaElements();
        postState(true);
    }

    function bindBridgeIncoming() {
        const bridge = window.SingComfyBridge;
        if (!bridge) return;
        bridge.onmessage = (event) => {
            try {
                const msg = JSON.parse(event.data);
                if (!msg || !msg.type) return;
                if (msg.type === 'fx') api.applyFx(msg.cfg);
                else if (msg.type === 'loop') api.setLoop(msg.a, msg.b);
                else if (msg.type === 'pauseAll') api.pauseAll();
                else if (msg.type === 'seek') api.seekTo(msg.sec);
            } catch (_) {}
        };
    }
    bindBridgeIncoming();

    const api = {
        applyFx(cfg) {
            if (!cfg) return;
            fxConfig = { ...fxConfig, ...cfg };
            scanMediaElements();
            applyAllFx();
            postState(true);
        },
        setLoop(a, b) {
            loopA = typeof a === 'number' && Number.isFinite(a) ? a : null;
            loopB = typeof b === 'number' && Number.isFinite(b) ? b : null;
            syncLoopWatcher();
            postState(true);
        },
        seekTo(sec) {
            const el = pickPrimaryMedia();
            if (el && typeof sec === 'number' && Number.isFinite(sec)) {
                el.currentTime = Math.max(0, sec);
                postState(true);
            }
        },
        togglePlay() {
            const el = pickPrimaryMedia();
            if (!el) return;
            resumeAudioContext();
            if (el.paused) el.play().catch(() => {});
            else el.pause();
        },
        pauseAll() {
            for (const el of document.querySelectorAll('video, audio')) {
                try { if (!el.paused) el.pause(); } catch (_) {}
            }
            if (audioCtx && audioCtx.state === 'running') {
                audioCtx.suspend().catch(() => {});
            }
            syncLoopWatcher();
            postState(true);
        },
    };

    window.__singcomfyApi = api;
})();
