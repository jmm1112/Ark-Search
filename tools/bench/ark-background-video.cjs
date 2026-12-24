// Run with node tools/bench/ark-background-video.cjs from the repository root.
const assert = require('node:assert/strict')
const fs = require('node:fs')
const root = 'app/src/main/assets/ark/'
const manifest = JSON.parse(fs.readFileSync(root + 'manifest.json', 'utf8'))
const script = manifest.content_scripts.find(entry => entry.js.includes('rest.js'))
assert.equal(script?.run_at, 'document_start')
assert.equal(script.all_frames, true)
const video = overrides => ({
  localName: 'video', isConnected: true, paused: false, volume: 1,
  pause() { this.paused = true },
  play() { this.paused = false; return Promise.resolve() },
  ...overrides,
})
const sound = video({}), muted = video({muted:true}), silent = video({volume:0})
const call = video({muted:true, srcObject:{}}), stopped = video({muted:true, paused:true})
const removed = video({mozHasAudio:false}), late = video({muted:true})
const events = {}
const document = {
  hidden: true,
  addEventListener(name, handler) { events[name] = handler },
  querySelectorAll(selector) { return selector === 'video' ? [sound, muted, silent, call, stopped, removed] : [] },
}
new Function('document', fs.readFileSync(root + 'rest.js', 'utf8'))(document)
events.visibilitychange()
events.playing({target:late})
assert.ok(!sound.paused && !call.paused)
assert.ok([muted, silent, removed, late, stopped].every(v => v.paused))
removed.isConnected = false
document.hidden = false
events.visibilitychange()
assert.ok([muted, silent, late].every(v => !v.paused))
assert.ok(stopped.paused && removed.paused)
console.log('Background playback checks passed')
