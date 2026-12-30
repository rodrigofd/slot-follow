// Idea: a keycap leaps to its next slot and tows the mouse behind it on a glowing cord.
const linear = (id, stops, [x1, y1, x2, y2] = [0, 0, 0, 1]) =>
  `<linearGradient id="${id}" x1="${x1}" y1="${y1}" x2="${x2}" y2="${y2}">${stops
    .map(([offset, color]) => `<stop offset="${offset}" stop-color="${color}"/>`)
    .join('')}</linearGradient>`

const blur = (id, deviation) =>
  `<filter id="${id}" x="-100%" y="-100%" width="300%" height="300%" color-interpolation-filters="sRGB"><feGaussianBlur stdDeviation="${deviation}"/></filter>`

// Small sizes get a simpler, bolder drawing.
const levelFor = (px) => px <= 24 ? 'small' : px <= 56 ? 'medium' : 'large'

const defs = `<defs>
  ${linear('bg', [[0, '#8B5CFF'], [0.55, '#5B2BE0'], [1, '#2A0F8F']], [0, 0, 1, 1])}
  ${linear('keyTop', [[0, '#7CF5E4'], [1, '#12B5C9']], [0, 0, 1, 1])}
  ${linear('keySide', [[0, '#0E93AE'], [1, '#075A80']])}
  ${linear('mouse', [[0, '#FFFFFF'], [1, '#CFC9F5']], [0, 0, 1, 1])}
  ${linear('cord', [[0, '#FF4F7B'], [1, '#FFC857']], [0, 1, 1, 0])}
  ${blur('soft', 22)}${blur('glow', 20)}
</defs>`

const key = (x, y, s, r, glyph) => `<g transform="translate(${x} ${y}) rotate(${r}) scale(${s})">
  <rect x="-170" y="-130" width="340" height="330" rx="80" fill="#1A0A5E" opacity=".45" filter="url(#soft)"/>
  <rect x="-170" y="-150" width="340" height="330" rx="80" fill="url(#keySide)"/>
  <rect x="-145" y="-160" width="290" height="265" rx="66" fill="url(#keyTop)"/>
  <path d="M-88 -148H88" stroke="#fff" stroke-width="12" stroke-linecap="round" opacity=".75"/>
  ${glyph}</g>`

const arrow = `<path d="M-62 -28H50M4 -80L58 -28L4 24" fill="none" stroke="#fff" stroke-width="40" stroke-linecap="round" stroke-linejoin="round"/>`

const mouse = (x, y, s, r) => `<g transform="translate(${x} ${y}) rotate(${r}) scale(${s})">
  <rect x="-125" y="-165" width="250" height="370" rx="125" fill="#1A0A5E" opacity=".5" filter="url(#soft)"/>
  <rect x="-125" y="-190" width="250" height="370" rx="125" fill="url(#mouse)"/>
  <path d="M-125 -40H125" stroke="#8F83D8" stroke-width="12"/>
  <rect x="-24" y="-150" width="48" height="92" rx="24" fill="#5B2BE0"/></g>`

const cord = (d, w) => `<path d="${d}" fill="none" stroke="#FF6A6A" stroke-width="${w * 1.7}" opacity=".65" filter="url(#glow)"/>
  <path d="${d}" fill="none" stroke="url(#cord)" stroke-width="${w}" stroke-linecap="round"/>`

const cordWidth = (px) => ({ large: 34, medium: 46, small: 64 })[levelFor(px)]

// Everything stays inside the 1024 circle, because launchers may mask to one.
const body = (px) => `
  ${cord('M340 520C300 300 420 230 590 330', cordWidth(px))}
  ${mouse(322, 668, 1.06, 10)}
  ${key(706, 420, 1.16, 8, levelFor(px) === 'small' ? '' : arrow)}`

const wrap = (content, px, box) => `<svg xmlns="http://www.w3.org/2000/svg" width="${px}" height="${px}" viewBox="${box}">${defs}${content}</svg>`

export const draw = (px) => wrap(`<rect x="32" y="32" width="960" height="960" rx="230" fill="url(#bg)"/>${body(px)}`, px, '0 0 1024 1024')

// Android adaptive layers: the visible plate is the middle 72 of 108 units.
const LAYER = '-256 -256 1536 1536'
export const background = (px) => wrap('<rect x="-256" y="-256" width="1536" height="1536" fill="url(#bg)"/>', px, LAYER)
export const foreground = (px) => wrap(body(px), px, LAYER)

const circle = (px) => wrap(`<clipPath id="c"><circle cx="512" cy="512" r="512"/></clipPath><g clip-path="url(#c)">
  <rect width="1024" height="1024" fill="url(#bg)"/>${body(px)}</g>`, px, '0 0 1024 1024')

export const variants = [draw, circle, (px) => drawOff(px)]

// Paused: grey, and the cord is gone, so nothing follows.
const GREYS = { '#8B5CFF': '#A9B2C3', '#5B2BE0': '#7A859B', '#2A0F8F': '#535D73', '#7CF5E4': '#D5DBE6', '#12B5C9': '#9AA5B8',
  '#0E93AE': '#76829A', '#075A80': '#5A657B', '#CFC9F5': '#D3D8E2', '#8F83D8': '#8F99AD', '#1A0A5E': '#2B3242' }
export const drawOff = (px) => Object.entries(GREYS).reduce((svg, [from, to]) => svg.replaceAll(from, to),
  wrap(`<rect x="32" y="32" width="960" height="960" rx="230" fill="url(#bg)"/>
  ${mouse(322, 668, 1.06, 10)}${key(706, 420, 1.16, 8, '')}`, px, '0 0 1024 1024'))
