import { spawn } from 'node:child_process'
import { createHash } from 'node:crypto'
import { createReadStream, createWriteStream, existsSync, lstatSync, readFileSync, readdirSync, realpathSync, renameSync, writeFileSync } from 'node:fs'
import { chmod, copyFile, mkdir, mkdtemp, rmdir, unlink } from 'node:fs/promises'
import { dirname, isAbsolute, join, relative, sep } from 'node:path'
import { Transform, type Readable } from 'node:stream'
import { pipeline } from 'node:stream/promises'
import { app, net, shell, type IncomingMessage } from 'electron'
import type { UpdateInstallKind, UpdateState } from '../shared/types'
import { launchPortableUpdate } from './portableUpdate'

const RELEASES = 'https://github.com/WinThiha/singcomfy/releases'
const VERSION = /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$/
const CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000

interface UpdateMeta {
  lastCheckAt?: number
  skippedVersion?: string
}

interface ReleaseAsset {
  name: string
  digest?: string | null
  browser_download_url: string
  size: number
}

interface Release {
  tag_name: string
  draft: boolean
  html_url: string
  body?: string | null
  assets: ReleaseAsset[]
}

function compareVersions(a: string, b: string): number {
  const left = a.split('.').map(BigInt)
  const right = b.split('.').map(BigInt)
  for (let i = 0; i < 3; i++) {
    if (left[i] !== right[i]) return left[i] > right[i] ? 1 : -1
  }
  return 0
}

function runningAppImage(): { path: string; dev: number; ino: number } | undefined {
  const { APPIMAGE: image, APPDIR: mount } = process.env
  if (process.platform !== 'linux' || !image || !mount || !isAbsolute(image) || !isAbsolute(mount)) return
  try {
    const executable = relative(realpathSync(mount), realpathSync(process.execPath))
    if (!executable || executable === '..' || executable.startsWith('..' + sep) || isAbsolute(executable)) return
    if (!lstatSync(image).isFile()) return
    const path = realpathSync(image)
    const stat = lstatSync(path)
    if (stat.isFile()) return { path, dev: stat.dev, ino: stat.ino }
  } catch {
    // A missing mount or image means there is no verified update target.
  }
}

function installedOnWindows(): boolean {
  return process.platform === 'win32' && existsSync(join(dirname(process.execPath), 'Uninstall SingComfy.exe'))
}

function assetCandidates(version: string): Array<[string, UpdateInstallKind]> {
  if (process.platform === 'win32') {
    const installer: [string, UpdateInstallKind] = [`SingComfy-Setup-${version}.exe`, 'installer']
    return installedOnWindows()
      ? [installer]
      : [[`SingComfy-${version}-win.zip`, 'portable-zip'], installer]
  }
  if (process.platform !== 'linux' || !['x64', 'arm64'].includes(process.arch)) return []

  const arm = process.arch === 'arm64'
  const prefix = `SingComfy-${version}-linux-`
  const image = `${prefix}${arm ? 'arm64' : 'x86_64'}.AppImage`
  if (runningAppImage()) return [[image, 'appimage']]

  const candidates: Array<[string, UpdateInstallKind]> = []
  if (existsSync('/var/lib/dpkg/status') || existsSync('/usr/bin/dpkg')) {
    candidates.push([`${prefix}${arm ? 'arm64' : 'amd64'}.deb`, 'package'])
  }
  if (existsSync('/usr/bin/rpm')) {
    candidates.push([`${prefix}${arm ? 'aarch64' : 'x86_64'}.rpm`, 'package'])
  }
  return [...candidates, [image, 'reveal']]
}

function fileSize(path: string): number {
  try {
    const stat = lstatSync(path)
    return stat.isFile() ? stat.size : 0
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code !== 'ENOENT') throw error
    return 0
  }
}

async function removeFile(path: string): Promise<void> {
  try {
    await unlink(path)
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code !== 'ENOENT') throw error
  }
}

// Electron's net.fetch Response does not expose its final URL. Validate each
// redirect before following it so the entire asset request stays on HTTPS.
function requestAsset(url: string, signal: AbortSignal): Promise<IncomingMessage> {
  return new Promise((resolve, reject) => {
    signal.throwIfAborted()
    const request = net.request({ url, redirect: 'manual', credentials: 'omit' })
    const abort = (): void => {
      request.abort()
      reject(signal.reason)
    }
    signal.addEventListener('abort', abort, { once: true })
    request.once('close', () => signal.removeEventListener('abort', abort))
    request.on('redirect', (_status, _method, target) => {
      if (target.startsWith('https://')) request.followRedirect()
      else {
        request.abort()
        reject(new Error('The update download redirected to an insecure URL.'))
      }
    })
    request.once('error', reject)
    request.once('response', (response) => {
      if (response.statusCode === 200) resolve(response)
      else {
        request.abort()
        reject(new Error(`Download failed (HTTP ${response.statusCode}).`))
      }
    })
    request.end()
  })
}

export class DesktopUpdater {
  private readonly currentVersion = app.getVersion()
  private readonly metaPath = join(app.getPath('userData'), 'update-meta.json')
  private readonly updatesDir = join(app.getPath('userData'), 'updates')
  private readonly meta: UpdateMeta = {}
  private readonly startupCleanup: Promise<void>
  private state = this.idleState()
  private asset: ReleaseAsset | undefined
  private checkController: AbortController | undefined
  private transfer: { controller: AbortController; done: Promise<void> } | undefined
  private disposed = false

  constructor(private readonly onStateChanged: (state: UpdateState) => void) {
    try {
      const saved: UpdateMeta | null = JSON.parse(readFileSync(this.metaPath, 'utf8'))
      if (Number.isFinite(saved?.lastCheckAt)) this.meta.lastCheckAt = saved?.lastCheckAt
      if (typeof saved?.skippedVersion === 'string') this.meta.skippedVersion = saved.skippedVersion
    } catch (error) {
      if ((error as NodeJS.ErrnoException).code !== 'ENOENT') console.warn('Could not read update metadata', error)
    }
    this.startupCleanup = this.cleanStaleFiles().catch((error) => console.warn('Could not clean update downloads', error))
  }

  private async cleanStaleFiles(): Promise<void> {
    if (!existsSync(this.updatesDir)) return
    const entries = readdirSync(this.updatesDir, { withFileTypes: true })
    for (const entry of entries) {
      if (!entry.isFile()) continue
      const version = /^SingComfy-(?:Setup-)?(\d+\.\d+\.\d+)[.-]/.exec(entry.name)?.[1]
      if (entry.name.endsWith('.part') || (version && VERSION.test(this.currentVersion) && compareVersions(version, this.currentVersion) <= 0)) {
        await removeFile(join(this.updatesDir, entry.name))
      }
    }
  }

  private idleState(): UpdateState {
    return {
      currentVersion: this.currentVersion, status: 'idle', version: null, notes: '', pageUrl: null,
      assetName: null, installKind: 'external', bytesDownloaded: 0, totalBytes: 0,
      error: null, bannerDismissed: false,
    }
  }

  private publish(partial: Partial<UpdateState>): void {
    if (this.disposed) return
    this.state = { ...this.state, ...partial }
    this.onStateChanged(this.state)
  }

  private saveMeta(meta: UpdateMeta): void {
    const temp = this.metaPath + '.tmp'
    writeFileSync(temp, JSON.stringify(meta))
    renameSync(temp, this.metaPath)
    Object.assign(this.meta, meta)
  }

  private fail(message: string, error: unknown): void {
    console.warn(message, error)
    this.publish({ status: 'error', error: error instanceof Error ? `${message} ${error.message}` : message, bannerDismissed: false })
  }

  getState(): UpdateState {
    return this.state
  }

  async startAutoCheck(): Promise<void> {
    if (!app.isPackaged || this.state.status !== 'idle' || Date.now() - (this.meta.lastCheckAt ?? 0) < CHECK_INTERVAL_MS) return
    await this.check(false)
  }

  async check(force = true): Promise<UpdateState> {
    if (this.disposed || this.transfer || this.state.status === 'installing' || this.state.status === 'checking') return this.state
    if (this.checkController && !force) return this.state
    this.checkController?.abort()
    const controller = new AbortController()
    this.checkController = controller
    const previous = this.state
    this.asset = undefined
    if (force) this.publish({ ...this.idleState(), status: 'checking' })
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(15_000)])
    try {
      this.saveMeta({ ...this.meta, lastCheckAt: Date.now() })
    } catch (error) {
      console.warn('Could not save update check time', error)
      this.meta.lastCheckAt = Date.now()
    }
    try {
      const response = await net.fetch('https://api.github.com/repos/WinThiha/singcomfy/releases?per_page=20', {
        headers: { Accept: 'application/vnd.github+json', 'User-Agent': `SingComfy-Desktop/${this.currentVersion}` },
        credentials: 'omit',
        redirect: 'error',
        signal,
      })
      if (!response.ok) throw new Error(`GitHub returned HTTP ${response.status}.`)
      const releases: Release[] = await response.json()
      signal.throwIfAborted()
      const current = this.currentVersion.split(/[+-]/, 1)[0]
      if (!VERSION.test(current)) throw new Error('The installed version could not be compared.')
      const latest = releases
        .flatMap((release) => {
          if (release?.draft !== false || typeof release.tag_name !== 'string' || !release.tag_name.startsWith('desktop-v')) return []
          const version = release.tag_name.slice('desktop-v'.length)
          const pageUrl = `${RELEASES}/tag/${release.tag_name}`
          return VERSION.test(version) && !/\s/.test(version) && release.html_url === pageUrl && compareVersions(version, current) > 0
            ? [{ release, version, pageUrl }]
            : []
        })
        .sort((a, b) => compareVersions(b.version, a.version))[0]
      if (!latest || (!force && latest.version === this.meta.skippedVersion)) {
        this.publish({ ...this.idleState(), status: force ? 'up-to-date' : 'idle' })
        return this.state
      }

      const { release, version, pageUrl } = latest
      let installKind: UpdateInstallKind = 'external'
      for (const [name, kind] of assetCandidates(version)) {
        const url = `${RELEASES}/download/${release.tag_name}/${name}`
        const asset = release.assets?.find((item) => item?.name === name && item.browser_download_url === url)
        if (asset) {
          // Without a release digest, offer the release page instead of a silent install.
          if (kind === 'installer' && installedOnWindows() && !/^sha256:[a-f0-9]{64}$/.test(asset.digest ?? '')) continue
          this.asset = { ...asset, size: Number.isSafeInteger(asset.size) && asset.size > 0 ? asset.size : 0 }
          installKind = kind
          break
        }
      }
      const assetName = this.asset?.name ?? null
      const totalBytes = this.asset?.size || 0
      const size = assetName ? fileSize(join(this.updatesDir, assetName)) : 0
      const downloaded = size > 0 && (!totalBytes || size === totalBytes)
      this.publish({
        status: downloaded ? 'downloaded' : 'available', version,
        notes: typeof release.body === 'string' ? release.body : '', pageUrl, assetName,
        installKind, bytesDownloaded: downloaded ? size : 0, totalBytes,
        bannerDismissed: previous.version === version && previous.bannerDismissed,
      })
    } catch (error) {
      if (!controller.signal.aborted && force) this.fail('Could not check for updates.', error)
    } finally {
      if (this.checkController === controller) this.checkController = undefined
    }
    return this.state
  }

  async download(): Promise<void> {
    const asset = this.asset
    if (this.disposed || this.transfer || !asset || !['available', 'error'].includes(this.state.status)) return
    const controller = new AbortController()
    const done = this.downloadAsset(asset, controller.signal)
    this.transfer = { controller, done }
    try {
      await done
    } finally {
      this.transfer = undefined
    }
  }

  private async downloadAsset(asset: ReleaseAsset, signal: AbortSignal): Promise<void> {
    const file = join(this.updatesDir, asset.name)
    const part = file + '.part'
    this.publish({ status: 'downloading', error: null, bytesDownloaded: 0 })
    try {
      await this.startupCleanup
      signal.throwIfAborted()
      await mkdir(this.updatesDir, { recursive: true })
      const response = await requestAsset(asset.browser_download_url, signal)
      const totalBytes = asset.size || Number(response.headers['content-length']) || 0
      let bytesDownloaded = 0
      let lastProgressAt = 0
      const progress = new Transform({
        transform: (chunk: Buffer, _encoding, callback) => {
          bytesDownloaded += chunk.length
          const now = Date.now()
          if (now - lastProgressAt >= 150) {
            lastProgressAt = now
            this.publish({ bytesDownloaded, totalBytes })
          }
          callback(null, chunk)
        },
      })
      // Electron's IncomingMessage extends Readable at runtime.
      await pipeline(response as unknown as Readable, progress, createWriteStream(part, { flags: 'wx' }), { signal })
      signal.throwIfAborted()
      if (!bytesDownloaded || (totalBytes && bytesDownloaded !== totalBytes)) throw new Error('The update file is incomplete.')
      // Commit synchronously after the final abort check so cancellation cannot
      // land between the rename and publication of the completed download.
      renameSync(part, file)
      this.publish({ status: 'downloaded', bytesDownloaded, totalBytes: totalBytes || bytesDownloaded, bannerDismissed: false })
    } catch (error) {
      try {
        await removeFile(part)
      } catch (cleanupError) {
        this.fail('Could not remove the partial download.', cleanupError)
        return
      }
      if (signal.aborted) this.publish({ status: 'available', bytesDownloaded: 0 })
      else this.fail('Could not download the update.', error)
    }
  }

  async cancelDownload(): Promise<void> {
    this.transfer?.controller.abort()
    await this.transfer?.done
  }

  async install(): Promise<void> {
    const { assetName, status, installKind, bytesDownloaded } = this.state
    if (this.disposed || status !== 'downloaded' || !assetName) return
    const file = join(this.updatesDir, assetName)
    this.publish({ status: 'installing' })
    try {
      if (!bytesDownloaded || fileSize(file) !== bytesDownloaded) throw new Error('The downloaded file is missing or incomplete.')
      if (installKind === 'portable-zip') {
        await launchPortableUpdate(file, this.updatesDir, () => !this.disposed)
        if (!this.disposed) app.quit()
        return
      }
      if (installKind === 'appimage') {
        const image = runningAppImage()
        if (!image) throw new Error('Could not verify the running AppImage.')
        // Stage on the target filesystem, even if userData is on another mount.
        const dir = await mkdtemp(join(dirname(image.path), '.singcomfy-update-'))
        const temp = join(dir, assetName)
        try {
          await chmod(file, 0o755)
          await copyFile(file, temp)
          await chmod(temp, 0o755)
          if (this.disposed) return
          const target = runningAppImage()
          if (!target || target.path !== image.path || target.dev !== image.dev || target.ino !== image.ino) {
            throw new Error('The running AppImage changed while preparing the update.')
          }
          renameSync(temp, image.path)
        } finally {
          await removeFile(temp).then(() => rmdir(dir))
            .catch((error) => console.warn('Could not clean AppImage staging files', error))
        }
        app.relaunch({ execPath: image.path })
        app.quit()
        return
      }
      if (installKind === 'installer' && installedOnWindows()) {
        // Cached installers also need verification before unattended execution.
        const hash = createHash('sha256')
        for await (const chunk of createReadStream(file)) hash.update(chunk)
        if (this.disposed) return
        if (this.asset?.digest !== `sha256:${hash.digest('hex')}`) {
          this.publish({ bytesDownloaded: 0 }) // Retry must download a fresh copy.
          throw new Error('Could not verify the installer against the GitHub release.')
        }
        const child = spawn(file, ['/S', '--updated', '--force-run'], {
          detached: true, stdio: 'ignore',
        })
        await new Promise<void>((resolve, reject) => {
          child.once('spawn', resolve)
          child.once('error', reject)
        })
        child.unref()
        app.quit()
        return
      }
      if (installKind === 'installer' || installKind === 'package') {
        const error = await shell.openPath(file)
        if (installKind === 'installer') {
          if (error) throw new Error(error)
          app.quit()
          return
        }
        if (error) shell.showItemInFolder(file)
      } else if (installKind === 'reveal') {
        shell.showItemInFolder(file)
      }
      this.publish({ status: 'downloaded' })
    } catch (error) {
      this.fail('Could not open the update.', error)
    }
  }

  skip(): void {
    if (this.state.status !== 'available' || !this.state.version) return
    try {
      this.saveMeta({ ...this.meta, skippedVersion: this.state.version })
      this.asset = undefined
      this.publish(this.idleState())
    } catch (error) {
      this.fail('Could not skip the update.', error)
    }
  }

  dismissBanner(): void {
    this.publish({ bannerDismissed: true })
  }

  async openReleasePage(): Promise<void> {
    const { pageUrl, version } = this.state
    if (!version || pageUrl !== `${RELEASES}/tag/desktop-v${version}`) return
    try {
      await shell.openExternal(pageUrl)
    } catch (error) {
      this.fail('Could not open the release page.', error)
    }
  }

  async dispose(): Promise<void> {
    this.disposed = true
    this.checkController?.abort()
    await this.cancelDownload()
  }
}
