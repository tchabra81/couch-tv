import type { JSX } from "preact"

const P = (d: string, fill = false) => (props: JSX.SVGAttributes<SVGSVGElement>) => (
  <svg viewBox="0 0 24 24" fill={fill ? "currentColor" : "none"} stroke={fill ? "none" : "currentColor"} stroke-width="2" stroke-linecap="round" stroke-linejoin="round" {...props}>
    <path d={d} />
  </svg>
)

export const Icon = {
  home: P("M3 10.5 12 3l9 7.5V20a1 1 0 0 1-1 1h-5v-6h-6v6H4a1 1 0 0 1-1-1z"),
  live: P("M3 7h18v12H3zM8 3l4 4 4-4"),
  sports: P("M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM3.6 9h16.8M3.6 15h16.8M12 3c2.5 2.4 3.8 5.4 3.8 9s-1.3 6.6-3.8 9c-2.5-2.4-3.8-5.4-3.8-9S9.5 5.4 12 3z"),
  movie: P("M4 5h16v14H4zM4 9h16M8 5v4M12 5v4M16 5v4"),
  shows: P("M4 6h16v11H4zM9 21h6M12 17v4"),
  list: P("M6 3.5h12v17l-6-4.2-6 4.2z"),
  search: P("M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM20 20l-4-4"),
  gear: P("M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6zM19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z"),
  play: P("M7 4.5v15a.5.5 0 0 0 .8.4l11.6-7.5a.5.5 0 0 0 0-.8L7.8 4.1a.5.5 0 0 0-.8.4z", true),
  plus: P("M12 5v14M5 12h14"),
  film: P("M4 5h16v14H4zM8 5v14M16 5v14M4 9h4M4 15h4M16 9h4M16 15h4"),
  check: P("M5 12.5l4.5 4.5L19 7.5"),
  star: P("M12 3.5l2.6 5.3 5.9.9-4.3 4.1 1 5.8-5.2-2.7-5.2 2.7 1-5.8-4.3-4.1 5.9-.9z", true),
  back: P("M15 5l-7 7 7 7"),
  next: P("M9 5l7 7-7 7"),
  up: P("M6 15l6-6 6 6"),
  down: P("M6 9l6 6 6-6"),
  close: P("M6 6l12 12M18 6 6 18"),
  expand: P("M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5"),
  sound: P("M4 9h4l5-4v14l-5-4H4zM16.5 8.5a5 5 0 0 1 0 7M19 6a8.5 8.5 0 0 1 0 12"),
  mute: P("M4 9h4l5-4v14l-5-4H4zM17 9l5 6M22 9l-5 6"),
  grid: P("M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z"),
  channels: P("M4 6h16M4 12h16M4 18h10"),
  more: P("M5 12h.01M12 12h.01M19 12h.01"),
  eye: P("M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12zM12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6z"),
  eyeOff: P("M3 3l18 18M10.6 5.1A10 10 0 0 1 12 5c6.5 0 10 7 10 7a17 17 0 0 1-3.2 4M6.6 6.6C3.8 8.4 2 12 2 12s3.5 7 10 7a9.7 9.7 0 0 0 5.4-1.6M9.9 9.9a3 3 0 0 0 4.2 4.2"),
  edit: P("M4 20h4L19 9l-4-4L4 16zM14 6l4 4"),
  trash: P("M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13"),
  restart: P("M4 12a8 8 0 1 0 2.3-5.7M4 4v5h5"),
  refresh: P("M20 12a8 8 0 1 1-2.3-5.7M20 4v5h-5"),
  sync: P("M4 12a8 8 0 0 1 13.7-5.7L20 8M20 4v4h-4M20 12a8 8 0 0 1-13.7 5.7L4 16M4 20v-4h4"),
  pip: P("M3 5h18v14H3zM12 11h7v6h-7z"),
}

/** The Couch TV mark: a sofa with a play button cut into the back. */
export function Mark({ size = 26 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 64 64" aria-hidden="true">
      <path d="M12 22a8 8 0 0 1 8-8h24a8 8 0 0 1 8 8v8H12z" fill="#fff" />
      <path d="M6 30a5 5 0 0 1 10 0v6h32v-6a5 5 0 0 1 10 0v16a4 4 0 0 1-4 4H10a4 4 0 0 1-4-4z" fill="#fff" />
      <path d="M12 50h6v4h-6zM46 50h6v4h-6z" fill="#fff" />
      <path d="M28 17.5v11l9-5.5z" fill="#C9303D" />
    </svg>
  )
}
