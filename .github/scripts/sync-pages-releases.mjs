import { cp, readFile, writeFile } from 'node:fs/promises';
import { join } from 'node:path';

const assetPatterns = {
  'win-exe': /Setup-.*\.exe$/i,
  'win-zip': /-win\.zip$/i,
  'linux-x64-deb': /linux-amd64\.deb$/i,
  'linux-x64-rpm': /linux-x86_64\.rpm$/i,
  'linux-x64-appimage': /linux-x86_64\.AppImage$/i,
  'linux-arm64-deb': /linux-arm64\.deb$/i,
  'linux-arm64-rpm': /linux-aarch64\.rpm$/i,
  'linux-arm64-appimage': /linux-arm64\.AppImage$/i,
};

const entities = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };

function escapeHtml(value) {
  return value.replace(/[&<>"']/g, (character) => entities[character]);
}

// Match attributes independently so text inside a quoted value cannot look like an attribute.
function attributes(tag) {
  return [...tag.matchAll(/\s+([^\s"'<>/=]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+)))?/g)];
}

function attributeValue(attrs, name) {
  const match = attrs.find((attr) => attr[1].toLowerCase() === name);
  return match?.[2] ?? match?.[3] ?? match?.[4];
}

function updateLinks(html, desktop, assets) {
  return html.replace(/<a(?=[\s>])(?:[^'"<>]|"[^"]*"|'[^']*')*>/gi, (tag) => {
    const attrs = attributes(tag);
    const url = attributeValue(attrs, 'data-release-link') === 'desktop-release'
      ? desktop.html_url
      : assets.get(attributeValue(attrs, 'data-release-asset'))?.browser_download_url;
    if (!url) return tag;

    const href = attrs.find((attr) => attr[1].toLowerCase() === 'href');
    const replacement = ' href="' + escapeHtml(url) + '"';
    return href
      ? tag.slice(0, href.index) + replacement + tag.slice(href.index + href[0].length)
      : tag.slice(0, -1) + replacement + '>';
  });
}

function updateText(html, desktopVersion, assets) {
  // Release text markers wrap a single text node in the Pages template.
  return html.replace(/(<([a-z][\w:-]*)(?=[\s>])(?:[^'"<>]|"[^"]*"|'[^']*')*>)([^<]*)(<\/\2\s*>)/gi,
    (element, openingTag, _name, _text, closingTag) => {
      const attrs = attributes(openingTag);
      const value = attributeValue(attrs, 'data-release-field') === 'desktop-version'
        ? 'v' + desktopVersion
        : assets.get(attributeValue(attrs, 'data-release-filename'))?.name;
      return value === undefined ? element : openingTag + escapeHtml(value) + closingTag;
    });
}

function updateAndroidVersion(html, version) {
  return html.replace(/(<script(?=[\s>])(?:[^'"<>]|"[^"]*"|'[^']*')*>)([\s\S]*?)(<\/script\s*>)/gi,
    (element, openingTag, json, closingTag) => {
      if (attributeValue(attributes(openingTag), 'type') !== 'application/ld+json') return element;
      if (JSON.parse(json)['@type'] !== 'SoftwareApplication') return element;

      const value = JSON.stringify(version).replace(/</g, '\\u003c');
      const updated = json.replace(/("softwareVersion"\s*:\s*)"(?:[^"\\]|\\.)*"/,
        (_property, prefix) => prefix + value);
      return openingTag + updated + closingTag;
    });
}

function updateSitemap(xml, releaseDates) {
  return xml.replace(/<url>[\s\S]*?<\/url>/g, (entry) => {
    if (!/<loc>\s*https:\/\/winthiha\.github\.io\/singcomfy\/\s*<\/loc>/.test(entry)) return entry;

    return entry.replace(/(<lastmod>\s*)(\d{4}-\d{2}-\d{2})(\s*<\/lastmod>)/,
      (_element, openingTag, date, closingTag) => {
        const newest = [date, ...releaseDates].sort().at(-1);
        return openingTag + newest + closingTag;
      });
  });
}

const [srcDir, outDir] = process.argv.slice(2);
if (!srcDir || !outDir) {
  throw new Error('Usage: node .github/scripts/sync-pages-releases.mjs <srcDir> <outDir>');
}

async function fetchReleases(repo, token) {
  const headers = {
    Accept: 'application/vnd.github+json',
    'User-Agent': 'singcomfy-pages-sync',
  };
  if (token) headers.Authorization = 'Bearer ' + token;

  // Prefer GraphQL when authenticated: GitHub's REST /releases list can lag behind newly created releases.
  if (token) {
    const [owner, name] = repo.split('/');
    const query = `query($owner: String!, $name: String!) {
      repository(owner: $owner, name: $name) {
        releases(first: 30, orderBy: { field: CREATED_AT, direction: DESC }) {
          nodes {
            tagName
            isDraft
            isPrerelease
            publishedAt
            url
            releaseAssets(first: 30) {
              nodes { name downloadUrl }
            }
          }
        }
      }
    }`;
    const res = await fetch('https://api.github.com/graphql', {
      method: 'POST',
      headers: { ...headers, 'Content-Type': 'application/json' },
      body: JSON.stringify({ query, variables: { owner, name } }),
    });
    if (!res.ok) {
      throw new Error('GitHub GraphQL releases request for ' + repo + ' failed: HTTP ' + res.status + ' ' + res.statusText);
    }
    const body = await res.json();
    if (body.errors?.length) {
      throw new Error('GitHub GraphQL releases query failed: ' + body.errors.map((e) => e.message).join('; '));
    }
    const nodes = body.data?.repository?.releases?.nodes ?? [];
    return nodes.map((node) => ({
      tag_name: node.tagName,
      draft: Boolean(node.isDraft),
      prerelease: Boolean(node.isPrerelease),
      published_at: node.publishedAt,
      html_url: node.url,
      assets: (node.releaseAssets?.nodes ?? []).map((a) => ({
        name: a.name,
        browser_download_url: a.downloadUrl,
      })),
    }));
  }

  const response = await fetch('https://api.github.com/repos/' + repo + '/releases?per_page=30', { headers });
  if (!response.ok) {
    throw new Error('GitHub releases request for ' + repo + ' failed: HTTP ' + response.status + ' ' + response.statusText);
  }
  return await response.json();
}

const repo = process.env.GITHUB_REPOSITORY || 'WinThiha/singcomfy';
const releases = (await fetchReleases(repo, process.env.GITHUB_TOKEN))
  .filter((release) => !release.draft)
  .sort((a, b) => Date.parse(b.published_at) - Date.parse(a.published_at));
const android = releases.find((release) => !release.prerelease && /^v\d/.test(release.tag_name));
const desktop = releases.find((release) => /^desktop-v\d/.test(release.tag_name));
if (!android || !desktop) {
  throw new Error('Expected a published Android stable release and a published desktop release in ' + repo);
}

const androidVersion = android.tag_name.replace(/^v/, '');
const desktopVersion = desktop.tag_name.replace(/^desktop-v/, '');
const releaseDates = [android.published_at, desktop.published_at].map((timestamp) => timestamp.slice(0, 10));
const assets = new Map();
for (const [key, pattern] of Object.entries(assetPatterns)) {
  const asset = desktop.assets.find(({ name }) => pattern.test(name));
  if (asset) assets.set(key, asset);
}

await cp(srcDir, outDir, { recursive: true });

const indexPath = join(outDir, 'index.html');
const sitemapPath = join(outDir, 'sitemap.xml');
const [html, sitemap] = await Promise.all([readFile(indexPath, 'utf8'), readFile(sitemapPath, 'utf8')]);
const updatedHtml = updateText(updateLinks(updateAndroidVersion(html, androidVersion), desktop, assets), desktopVersion, assets);
await Promise.all([
  writeFile(indexPath, updatedHtml),
  writeFile(sitemapPath, updateSitemap(sitemap, releaseDates)),
]);
