// Builds on.ico and off.ico from the app's own icon: node windows/icon/build.mjs
// Uses Chrome to draw them. Set CHROME to its path if it is not in the usual Windows folder.
import { execFileSync } from 'node:child_process'
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { draw, drawOff } from '../../icon/art.mjs'

const CHROME = process.env.CHROME ?? path.join(process.env.ProgramFiles ?? '', 'Google/Chrome/Application/chrome.exe')
const SIZES = [16, 20, 24, 28, 32, 36, 40, 48, 64, 72, 96, 128, 256]

function render(svg, size, work)
{
  const page = path.join(work, 'page.html')
  const png = path.join(work, `${size}.png`)
  // Chrome has a minimum window size, so small icons are drawn on a canvas and read back.
  writeFileSync(page, `<!doctype html><pre></pre><script type="module">
    const image = new Image()
    image.src = 'data:image/svg+xml;base64,${Buffer.from(svg).toString('base64')}'
    await image.decode()
    const canvas = Object.assign(document.createElement('canvas'), { width: ${size}, height: ${size} })
    canvas.getContext('2d').drawImage(image, 0, 0)
    document.querySelector('pre').textContent = 'PNG:' + canvas.toDataURL('image/png').split(',')[1] + ':END'
  </script>`)
  const dom = execFileSync(CHROME, ['--headless=new', '--disable-gpu', `--user-data-dir=${path.join(work, 'profile')}`,
    '--virtual-time-budget=5000', '--dump-dom', pathToFileURL(page).href], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] })
  writeFileSync(png, Buffer.from(dom.match(/PNG:(.+?):END/s)[1], 'base64'))
  return readFileSync(png)
}

for (const [name, art] of Object.entries({ on: draw, off: drawOff }))
{
  const work = mkdtempSync(path.join(tmpdir(), 'slot-ico-'))
  try
  {
    const images = SIZES.map((size) => render(art(size), size, work))
    const header = Buffer.alloc(6 + 16 * images.length)
    header.writeUInt16LE(1, 2)
    header.writeUInt16LE(images.length, 4)
    let offset = header.length
    images.forEach((image, i) =>
    {
      const entry = 6 + 16 * i
      header.writeUInt8(SIZES[i] % 256, entry)
      header.writeUInt8(SIZES[i] % 256, entry + 1)
      header.writeUInt16LE(1, entry + 4)
      header.writeUInt16LE(32, entry + 6)
      header.writeUInt32LE(image.length, entry + 8)
      header.writeUInt32LE(offset, entry + 12)
      offset += image.length
    })
    writeFileSync(fileURLToPath(new URL(`${name}.ico`, import.meta.url)), Buffer.concat([header, ...images]))
  }
  finally
  {
    rmSync(work, { recursive: true, force: true, maxRetries: 10, retryDelay: 200 })
  }
}
