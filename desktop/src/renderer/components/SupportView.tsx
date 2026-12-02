import React, { useCallback, useEffect, useState } from 'react'
import { Icon } from './Icons'

const DONATE_BASE_URL = 'https://winthiha.github.io/singcomfy/donate/'
const CACHE_KEY = 'singcomfy_donate_cache_v1'

interface DonateMethod {
  id: string
  label: string
  accent?: string
  accountName: string
  accountNumber: string
  qrImage: string
  enabled?: boolean
}

interface DonateConfig {
  version?: number
  message?: string
  methods: DonateMethod[]
}

interface CachedDonateData {
  config: DonateConfig
  qrDataUrls: Record<string, string>
}

function readCache(): CachedDonateData | null {
  try {
    const raw = window.localStorage.getItem(CACHE_KEY)
    if (!raw) return null
    const parsed = JSON.parse(raw) as CachedDonateData
    if (!parsed?.config || !Array.isArray(parsed.config.methods)) return null
    return {
      config: parsed.config,
      qrDataUrls: parsed.qrDataUrls && typeof parsed.qrDataUrls === 'object' ? parsed.qrDataUrls : {},
    }
  } catch {
    return null
  }
}

function writeCache(data: CachedDonateData): void {
  try {
    window.localStorage.setItem(CACHE_KEY, JSON.stringify(data))
  } catch {
    // Ignore storage quota issues
  }
}

async function blobToDataUrl(blob: Blob): Promise<string> {
  return await new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(typeof reader.result === 'string' ? reader.result : '')
    reader.onerror = () => reject(reader.error ?? new Error('Failed to read image'))
    reader.readAsDataURL(blob)
  })
}

function safeAccent(hex?: string): string {
  return hex && /^#[0-9a-fA-F]{3,8}$/.test(hex) ? hex : '#ff3d8b'
}

function qrCacheKey(method: DonateMethod): string {
  return `${method.id}::${method.qrImage}::${method.accountName}::${method.accountNumber}`
}

function resolveQrUrl(qrImage: string): string {
  return `${DONATE_BASE_URL}${qrImage.replace(/^\/+/, '')}`
}

export function SupportView(): React.ReactElement {
  const initialCache = readCache()
  const [config, setConfig] = useState<DonateConfig | null>(initialCache?.config ?? null)
  const [qrDataUrls, setQrDataUrls] = useState<Record<string, string>>(initialCache?.qrDataUrls ?? {})
  const [loading, setLoading] = useState<boolean>(!initialCache)
  const [error, setError] = useState<string | null>(null)
  const [copiedId, setCopiedId] = useState<string | null>(null)

  const loadDonateInfo = useCallback(async (isRetry = false): Promise<void> => {
    if (isRetry) {
      setLoading(true)
      setError(null)
    }
    try {
      const res = await fetch(`${DONATE_BASE_URL}config.json`, { cache: 'no-cache' })
      if (!res.ok) throw new Error(`HTTP ${res.status}`)
      const nextConfig = (await res.json()) as DonateConfig
      if (!nextConfig || !Array.isArray(nextConfig.methods)) {
        throw new Error('Invalid donation configuration')
      }
      const prevCache = readCache()
      const prevQrMap = prevCache?.qrDataUrls ?? {}
      const enabledMethods = nextConfig.methods.filter((m) => m && m.enabled !== false)
      const nextQrMap: Record<string, string> = {}

      await Promise.all(
        enabledMethods.map(async (method) => {
          if (!method.qrImage) return
          const key = qrCacheKey(method)
          try {
            const imgRes = await fetch(resolveQrUrl(method.qrImage), { cache: 'no-cache' })
            if (!imgRes.ok) throw new Error(`HTTP ${imgRes.status}`)
            const dataUrl = await blobToDataUrl(await imgRes.blob())
            if (dataUrl) nextQrMap[key] = dataUrl
          } catch {
            // Only reuse a cached QR when id, qrImage, accountName, and accountNumber match exactly
            if (prevQrMap[key]) {
              nextQrMap[key] = prevQrMap[key]
            }
          }
        })
      )

      setConfig(nextConfig)
      setQrDataUrls(nextQrMap)
      writeCache({ config: nextConfig, qrDataUrls: nextQrMap })
      setError(null)
    } catch {
      setError('Unable to reach singcomfy donation info right now. Check your internet connection and try again.')
    } finally {
      setLoading(false)
    }
  }, [])

  useEffect(() => {
    void loadDonateInfo(false)
  }, [loadDonateInfo])

  const handleCopy = async (id: string, value: string): Promise<void> => {
    if (!value) return
    try {
      await navigator.clipboard.writeText(value)
      setCopiedId(id)
      window.setTimeout(() => {
        setCopiedId((cur) => (cur === id ? null : cur))
      }, 1600)
    } catch {
      // Clipboard unavailable
    }
  }

  const methods = (config?.methods ?? []).filter((m) => m && m.enabled !== false)

  return (
    <div className="pane-inner">
      <div className="view-header">
        <h2>Support SingComfy</h2>
        <span className="badge">Free &amp; Open Source</span>
      </div>

      <section className="card-box">
        <p style={{ fontSize: '0.82rem', color: 'var(--muted)', lineHeight: 1.55 }}>
          {config?.message ??
            'SingComfy is 100% free and open source with no ads. If it helps you sing in your key, you can support development via KBZPay or AYA Pay.'}
        </p>
      </section>

      {loading && methods.length === 0 ? (
        <section className="card-box support-state">
          <p style={{ fontSize: '0.82rem', color: 'var(--muted)' }}>Loading KBZPay &amp; AYA Pay QR codes…</p>
        </section>
      ) : null}

      {!loading && methods.length === 0 && error ? (
        <section className="card-box support-state">
          <p style={{ fontSize: '0.82rem', color: 'var(--muted)' }}>{error}</p>
          <div>
            <button type="button" className="btn-soft" onClick={() => void loadDonateInfo(true)}>
              <Icon name="reload" />
              Try again
            </button>
          </div>
        </section>
      ) : null}

      {!loading && config !== null && methods.length === 0 ? (
        <section className="card-box support-state">
          <p style={{ fontSize: '0.82rem', color: 'var(--muted)' }}>
            Donations are currently paused. Thank you for using SingComfy!
          </p>
        </section>
      ) : null}

      {methods.length > 0 ? (
        <div className="support-grid">
          {methods.map((method) => {
            const imgSrc = qrDataUrls[qrCacheKey(method)]
            const isCopied = copiedId === method.id
            return (
              <section key={method.id} className="card-box support-card">
                <span
                  className="support-pill"
                  style={{ background: safeAccent(method.accent) }}
                >
                  {method.label}
                </span>

                <div className="support-qr-frame">
                  {imgSrc ? (
                    <img
                      src={imgSrc}
                      alt={`${method.label} QR code`}
                      width={196}
                      height={196}
                    />
                  ) : (
                    <div
                      style={{
                        inlineSize: 196,
                        blockSize: 196,
                        display: 'grid',
                        placeItems: 'center',
                        color: '#444',
                        fontSize: '0.78rem',
                        textAlign: 'center',
                        padding: 12,
                      }}
                    >
                      QR image unavailable. Try again later.
                    </div>
                  )}
                </div>

                <div className="support-meta">
                  <strong className="support-name">{method.accountName}</strong>
                  {method.accountNumber ? (
                    <div className="support-number-row">
                      <code className="mono support-number">{method.accountNumber}</code>
                      <button
                        type="button"
                        className="btn-soft"
                        onClick={() => void handleCopy(method.id, method.accountNumber)}
                      >
                        <Icon name={isCopied ? 'check' : 'copy'} />
                        {isCopied ? 'Copied' : 'Copy'}
                      </button>
                    </div>
                  ) : null}
                </div>
              </section>
            )
          })}
        </div>
      ) : null}

      {error && methods.length > 0 ? (
        <p style={{ fontSize: '0.74rem', color: 'var(--subtle)' }}>
          Showing saved QR details (offline mode).
        </p>
      ) : null}
    </div>
  )
}
