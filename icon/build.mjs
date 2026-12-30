// Renders the launcher layers into the app's resources: node icon/build.mjs
// Uses Chrome to draw them. Set CHROME to its path if it is not in the usual Windows folder.
import { execFileSync } from 'node:child_process'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { background, foreground } from './art.mjs'

const CHROME = process.env.CHROME ?? path.join(process.env.ProgramFiles ?? '', 'Google/Chrome/Application/chrome.exe')
const RESOURCES = fileURLToPath(new URL('../app/src/main/res/drawable-nodpi/', import.meta.url))
const SIZE = 648 // 108 dp at 6x

for (const [name, draw] of Object.entries({ background, foreground }))
{
  const work = mkdtempSync(path.join(tmpdir(), 'slot-icon-'))
  try
  {
    const page = path.join(work, 'page.html')
    writeFileSync(page, `<!doctype html><style>body{margin:0;overflow:hidden}svg{display:block}</style>${draw(SIZE)}`)
    execFileSync(CHROME, ['--headless=new', '--disable-gpu', '--hide-scrollbars', '--force-device-scale-factor=1',
      '--default-background-color=00000000', `--user-data-dir=${path.join(work, 'profile')}`, `--window-size=${SIZE},${SIZE}`,
      `--screenshot=${path.join(RESOURCES, `ic_launcher_${name}.png`)}`, pathToFileURL(page).href], { stdio: 'ignore' })
  }
  finally
  {
    rmSync(work, { recursive: true, force: true, maxRetries: 10, retryDelay: 200 })
  }
}
