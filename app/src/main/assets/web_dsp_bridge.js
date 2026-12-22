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
            limiter,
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
                else if (msg.type === 'recordTap') api.setRecordTap(Boolean(msg.active));
                else if (msg.type === 'togglePlay') api.togglePlay();
                else if (msg.type === 'videoFocus') api.setVideoFocus(Boolean(msg.active), Boolean(msg.fill));
            } catch (_) {}
        };
    }
    bindBridgeIncoming();

    let recordTapActive = false;
    let recordTapNode = null;
    let recordTapSink = null;
    let recordOriginMs;
    const recordTappedNodes = new WeakSet();
    let recordRectTimer = 0;
    let lastRecordRectKey = '';
    let videoFocusActive = false;
    let videoFocusFill = false;
    let focusedVideoEl = null;

    function clearVideoFocusDom() {
        document.documentElement.classList.remove('singcomfy-focus-on', 'singcomfy-focus-fill');
        if (document.body) document.body.classList.remove('singcomfy-focus-on');
        document.querySelectorAll('.singcomfy-focus-video').forEach((n) => n.classList.remove('singcomfy-focus-video'));
        document.querySelectorAll('.singcomfy-focus-ancestor').forEach((n) => n.classList.remove('singcomfy-focus-ancestor'));
        focusedVideoEl = null;
        const st = document.getElementById('singcomfy-video-focus-style');
        if (st && st.parentNode) st.parentNode.removeChild(st);
    }

    function applyVideoFocusDom() {
        if (!videoFocusActive) {
            clearVideoFocusDom();
            return;
        }
        const el = pickPrimaryMedia();
        if (!el || el.tagName !== 'VIDEO') {
            clearVideoFocusDom();
            return;
        }
        let st = document.getElementById('singcomfy-video-focus-style');
        if (!st) {
            st = document.createElement('style');
            st.id = 'singcomfy-video-focus-style';
            st.textContent = [
                'html.singcomfy-focus-on, body.singcomfy-focus-on { overflow: hidden !important; background: #000 !important; margin: 0 !important; padding: 0 !important; }',
                'html.singcomfy-focus-on body *:not(.singcomfy-focus-ancestor):not(.singcomfy-focus-video) { visibility: hidden !important; opacity: 0 !important; pointer-events: none !important; }',
                '.singcomfy-focus-ancestor { transform: none !important; filter: none !important; perspective: none !important; contain: none !important; overflow: visible !important; z-index: 2147483646 !important; visibility: visible !important; opacity: 1 !important; background: transparent !important; }',
                '.singcomfy-focus-video { position: fixed !important; inset: 0 !important; top: 0 !important; left: 0 !important; right: 0 !important; bottom: 0 !important; width: 100vw !important; height: 100vh !important; max-width: none !important; max-height: none !important; min-width: 0 !important; min-height: 0 !important; margin: 0 !important; padding: 0 !important; background: #000 !important; z-index: 2147483647 !important; object-fit: contain !important; opacity: 1 !important; visibility: visible !important; }',
                'html.singcomfy-focus-fill .singcomfy-focus-video { object-fit: cover !important; }',
            ].join('\n');
            (document.head || document.documentElement).appendChild(st);
        }
        document.documentElement.classList.add('singcomfy-focus-on');
        document.documentElement.classList.toggle('singcomfy-focus-fill', videoFocusFill);
        if (document.body) document.body.classList.add('singcomfy-focus-on');

        if (focusedVideoEl !== el) {
            document.querySelectorAll('.singcomfy-focus-video').forEach((n) => n.classList.remove('singcomfy-focus-video'));
            document.querySelectorAll('.singcomfy-focus-ancestor').forEach((n) => n.classList.remove('singcomfy-focus-ancestor'));
            el.classList.add('singcomfy-focus-video');
            let p = el.parentElement;
            while (p && p !== document.documentElement) {
                p.classList.add('singcomfy-focus-ancestor');
                p = p.parentElement;
            }
            focusedVideoEl = el;
        }
    }

    function encodePcm16Base64(left, right) {
        const len = left.length;
        const bytes = new Uint8Array(len * 4);
        const view = new DataView(bytes.buffer);
        for (let i = 0; i < len; i++) {
            const l = Math.max(-1, Math.min(1, left[i]));
            const r = Math.max(-1, Math.min(1, right[i]));
            view.setInt16(i * 4, (l * 32767) | 0, true);
            view.setInt16(i * 4 + 2, (r * 32767) | 0, true);
        }
        let binary = '';
        const chunkSize = 0x8000;
        for (let i = 0; i < bytes.length; i += chunkSize) {
            binary += String.fromCharCode.apply(null, bytes.subarray(i, i + chunkSize));
        }
        return btoa(binary);
    }

    function ensureRecordTapGraph() {
        if (!recordTapActive || !audioCtx || workletStatus === 'loading') return;
        if (!recordTapNode) {
            recordTapSink = audioCtx.createGain();
            recordTapSink.gain.value = 0;
            recordOriginMs = undefined;
            audioCtx.onstatechange = () => { recordOriginMs = undefined; };
            function deliver(time, left, right) {
                if (!recordTapActive || !audioCtx) return;
                const bridge = window.SingComfyBridge;
                if (!bridge) return;
                // Never re-anchor a continuous render run on a noisy output timestamp.
                if (recordOriginMs === undefined) {
                    const stamp = audioCtx.getOutputTimestamp?.();
                    const render = performance.now() - audioCtx.currentTime * 1000;
                    const latency = (audioCtx.baseLatency || 0) + (audioCtx.outputLatency || 0);
                    const output = stamp?.performanceTime - stamp?.contextTime * 1000;
                    recordOriginMs = stamp?.contextTime > 0 && output >= render && output <= render + 1000
                        ? output : render + latency * 1000;
                }
                try {
                    bridge.postMessage(JSON.stringify({
                        type: 'recordAudio',
                        sampleRate: audioCtx.sampleRate,
                        firstFrameMs: performance.timeOrigin + recordOriginMs + time * 1000,
                        pcm16: encodePcm16Base64(left, right),
                    }));
                } catch (_) {}
            }
            if (workletStatus === 'worklet') {
                recordTapNode = new AudioWorkletNode(audioCtx, 'singcomfy-backing');
                recordTapNode.port.onmessage = ({ data }) => deliver(data.time, data.left, data.right);
            } else {
                recordTapNode = audioCtx.createScriptProcessor(2048, 2, 2);
                recordTapNode.onaudioprocess = ({ inputBuffer, playbackTime }) => {
                    const left = inputBuffer.getChannelData(0);
                    deliver(playbackTime - 2 * inputBuffer.duration, left,
                        inputBuffer.numberOfChannels > 1 ? inputBuffer.getChannelData(1) : left);
                };
            }
            recordTapNode.connect(recordTapSink);
            recordTapSink.connect(audioCtx.destination);
        }
        for (const el of document.querySelectorAll('video, audio')) {
            const entry = attached.get(el);
            const limiter = entry && entry.graph && entry.graph.limiter;
            if (limiter && !recordTappedNodes.has(limiter)) {
                try {
                    limiter.connect(recordTapNode);
                    recordTappedNodes.add(limiter);
                } catch (_) {}
            }
        }
    }

    function pushRecordVideoRect(force) {
        const bridge = window.SingComfyBridge;
        if (!bridge) return;
        const el = pickPrimaryMedia();
        const vw = window.innerWidth;
        const vh = window.innerHeight;
        let rect = null;
        if (el && el.tagName === 'VIDEO' && el.videoWidth > 0 && el.videoHeight > 0 && vw > 0 && vh > 0) {
            const box = el.getBoundingClientRect();
            if (box.width > 16 && box.height > 16) {
                const x = Math.max(0, Math.min(1, box.left / vw));
                const y = Math.max(0, Math.min(1, box.top / vh));
                const r = Math.max(0, Math.min(1, box.right / vw));
                const b = Math.max(0, Math.min(1, box.bottom / vh));
                if (r - x > 0.02 && b - y > 0.02) {
                    rect = { x, y, width: r - x, height: b - y };
                }
            }
        }
        const key = rect ? `${rect.x.toFixed(3)},${rect.y.toFixed(3)},${rect.width.toFixed(3)},${rect.height.toFixed(3)}` : 'null';
        if (force || key !== lastRecordRectKey) {
            lastRecordRectKey = key;
            try {
                bridge.postMessage(JSON.stringify({ type: 'recordRect', rect }));
            } catch (_) {}
        }
    }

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
        setRecordTap(active) {
            recordTapActive = Boolean(active);
            if (recordTapActive) {
                scanMediaElements();
                ensureRecordTapGraph();
                pushRecordVideoRect(true);
                if (!recordRectTimer) {
                    recordRectTimer = setInterval(() => {
                        ensureRecordTapGraph();
                        if (videoFocusActive) applyVideoFocusDom();
                        pushRecordVideoRect(false);
                    }, 200);
                }
            } else {
                if (recordRectTimer) {
                    clearInterval(recordRectTimer);
                    recordRectTimer = 0;
                }
                lastRecordRectKey = '';
                if (recordTapNode) {
                    audioCtx.onstatechange = null;
                    if (recordTapNode.port) recordTapNode.port.close();
                    else recordTapNode.onaudioprocess = null;
                    for (const { limiter } of activeGraphs) {
                        if (!recordTappedNodes.delete(limiter)) continue;
                        try { limiter.disconnect(recordTapNode); } catch (_) {}
                    }
                    try { recordTapNode.disconnect(); } catch (_) {}
                    recordTapNode = null;
                }
                if (recordTapSink) {
                    try { recordTapSink.disconnect(); } catch (_) {}
                    recordTapSink = null;
                }
                try {
                    window.SingComfyBridge && window.SingComfyBridge.postMessage(JSON.stringify({ type: 'recordRect', rect: null }));
                } catch (_) {}
            }
        },
        setVideoFocus(active, fill) {
            videoFocusActive = Boolean(active);
            videoFocusFill = Boolean(fill);
            applyVideoFocusDom();
            pushRecordVideoRect(true);
        },
    };

    window.__singcomfyApi = api;
})();
