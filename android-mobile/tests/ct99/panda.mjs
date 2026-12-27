// Load mobile TypeScript directly. No package installation, provider code or desktop renderer.
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { registerHooks } from 'node:module'
import { pathToFileURL } from 'node:url'

const root = pathToFileURL(process.argv[2] + '/')
const sample = JSON.parse(readFileSync(process.argv[3], 'utf8'))
const modules = new Set([
  'main/danmu/service', 'main/danmu/matcher', 'main/danmu/types', 'main/danmu/codec-pure',
  'mobile/danmu-codec', 'shared/hash', 'contract/constants', 'renderer/danmu-mobile',
  'renderer/danmu-engine', 'renderer/danmu-layout', 'renderer/player-coordinates', 'renderer/danmu-lanes',
].map(path => new URL(path + '.ts', root).href))
const platforms = ['Tencent', 'Bilibili', 'Youku', 'Iqiyi', 'Mango']
registerHooks({
  resolve(spec, { parentURL }) {
    const platform = platforms.find(p => spec === './sources/' + p.toLowerCase())
    if (platform) {
      // Service imports these by name before constructor injection. Deny the default path.
      const code = `function deny(){throw Error('offline')}
        export { deny as search${platform}, deny as get${platform}Episodes, deny as fetch${platform}Comments }`
      return { shortCircuit: true, url: 'data:text/javascript,' + encodeURIComponent(code) }
    }
    const url = spec === './codec' ? new URL('mobile/danmu-codec.ts', root).href
      : new URL(spec + '.ts', parentURL).href
    assert(modules.has(url), spec)
    return { shortCircuit: true, url, format: 'module-typescript' }
  },
})
const { DanmuService } = await import(new URL('main/danmu/service', root))
const { buildMobileDanmuComments, mobileDanmuPlacement, MOBILE_DANMU_SCROLL_DURATION_MS } =
  await import(new URL('renderer/danmu-mobile', root))
const { mobileDanmuTimeline, installDanmuLaneGuard } = await import(new URL('renderer/danmu-lanes', root))
const { renderOptions, emptyViewport } = await import(new URL('renderer/danmu-layout', root))

// The guard only sees a static right edge at entry. No tick, motion or DOM emulation.
function scrollLanes(input, options, placement, width, withPin) {
  const rows = input.slice(withPin ? 0 : 1, 3).map(r => [r.ms / 1000, r.mode, r.color, r.text])
  const pool = buildMobileDanmuComments(rows, options, placement.fontSize)
  const { comments, fixedTimes } = mobileDanmuTimeline(pool, 0, placement.area.lines)
  const channel = {
    direction: 'r2l', channelHeight: placement.channelSize, containerPos: { width, left: 0, right: width },
    danmu: { player: { currentTime: 0 } },
    channels: Array.from({ length: placement.area.lines }, () => ({
      queue: { top: [], bottom: [], scroll: [] }, operating: {}, bookId: {},
    })),
    addBullet() { throw Error('unexpected fallback') },
  }
  const undo = installDanmuLaneGuard({ main: { channel } }, () => fixedTimes)
  let scroll = 0
  for (const c of comments) {
    channel.danmu.player.currentTime = c.at / 1000
    const { result } = channel.addBullet({
      id: c.id, mode: c.mode, height: placement.channelSize, options: c,
      el: { setAttribute() {}, getBoundingClientRect: () => ({ right: width + 120 }) },
    })
    if (c.mode === 'top') assert(result)
    else if (result) scroll++
  }
  undo()
  return scroll
}

async function replay(profile, width, height) {
  const rows = sample[profile]
  const source = new Map(rows.map(r => [r.text, r]))
  const calls = { search: 0, episodes: 0, comments: 0 }
  const adapters = {}
  for (const name of platforms) {
    const platform = name.toLowerCase()
    adapters[platform] = {
      platform,
      async search() {
        calls.search++
        return platform === 'tencent' ? [{ id: 'sample', platform, title: sample.title, mediaId: 'ct99' }] : []
      },
      async episodes() {
        calls.episodes++
        return [2, 4].map(number => ({ number, title: '第' + number + '集', url: 'fixture:' + number }))
      },
      async comments(url) {
        calls.comments++
        assert.equal(url, 'fixture:4')
        return rows.map(({ ms, mode, color, text }) => ({ time: ms / 1000, mode, color, text }))
      },
    }
  }
  const service = new DanmuService({ adapters })
  const options = { fontSize: sample.font, speed: MOBILE_DANMU_SCROLL_DURATION_MS / sample.travel, area: 1,
    opacity: 1, colorMode: 'original', blockWords: [] }
  const bottom = Math.floor(height * sample.area / 100)
  const viewport = { ...emptyViewport, width, height, safeBottom: height - bottom }
  const placement = mobileDanmuPlacement(viewport, renderOptions(options, viewport, true, false), options)
  const { fontSize, channelSize, area, scrollDuration } = placement
  assert.equal(fontSize, sample.font)
  assert.equal(scrollDuration, sample.travel)
  assert(area.lines > 1 && area.end * height <= bottom)
  const pair = profile === 'regular' ? undefined : [false, true].map(pin => scrollLanes(rows, options, placement, width, pin))
  if (pair) assert.equal(pair[0], 2)
  let cold
  for (const pass of ['cold', 'hot']) {
    const before = { ...calls }
    const result = await service.fetch({ title: sample.title, episode: 4, episodeTitle: '第4集' })
    assert.equal(result.candidateId, 'sample')
    assert.equal(result.totalRaw, rows.length)
    assert.deepEqual(calls, { search: 5, episodes: 1, comments: 1 })
    if (cold) assert.equal(result, cold)
    cold = result
    const pool = buildMobileDanmuComments(result.comments, options, fontSize)
    assert.equal(pool.length, result.comments.length)
    let drift = 0
    for (const c of pool) {
      const input = source.get(c.txt)
      assert.equal(c.mode, ({ 1: 'scroll', 4: 'bottom', 5: 'top' })[input.mode])
      assert.equal(parseInt(c.style.color.slice(1), 16), input.color)
      assert.equal(c.start - c.at, 500)
      assert.equal(c.duration, input.mode === 1 ? sample.travel : 4000)
      drift = Math.max(drift, Math.abs(c.at - input.ms))
    }
    assert(drift <= 5)
    // Same fromMs argument as MobileDanmuOverlay.freshTimeline on open and seek.
    function timeline(ms) {
      assert(sample.pts.includes(ms))
      return mobileDanmuTimeline(pool, Math.max(0, ms - 50), area.lines).comments
    }
    const first = timeline(0).filter(c => c.at < 30000)
    const seeks = sample.seeks.map(ms => {
      const remaining = timeline(ms)
      return [ms, remaining[0]?.at, remaining.length]
    })
    assert.equal(first[0].at, 200)
    const delta = Object.fromEntries(Object.keys(calls).map(key => [key, calls[key] - before[key]]))
    console.log(JSON.stringify({ profile, width, pass, calls: delta, pair,
      raw: result.totalRaw, pool: pool.length, pool30: pool.filter(c => c.at < 30000).length, drift,
      lines: area.lines, pitch: channelSize, timeline30: first.length,
      first: first[0].at, last: first.at(-1).at, seeks }))
  }
}

for (const profile of ['regular', 'burst', 'dense']) {
  for (const [width, height] of sample.views) await replay(profile, width, height)
}
