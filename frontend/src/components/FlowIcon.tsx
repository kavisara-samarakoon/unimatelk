import type { ReactNode } from 'react'

const paths = {
  home: <path d="M3 11.5 12 4l9 7.5M5.5 10v10h4.2v-5.7h4.6V20h4.2V10"/>,
  discover: <><circle cx="12" cy="12" r="8.5"/><path d="m15.7 8.3-2 5.4-5.4 2 2-5.4 5.4-2Z"/></>,
  people: <><circle cx="9" cy="8" r="3"/><path d="M2.6 20v-2.2a4 4 0 0 1 4-4h4.8a4 4 0 0 1 4 4V20m1-15a3 3 0 0 1 0 6m2 3a3.7 3.7 0 0 1 3 3.8V20"/></>,
  chat: <path d="M8 19.2 4 21l.7-4A5.4 5.4 0 0 1 3 13V9a5 5 0 0 1 5-5h8a5 5 0 0 1 5 5v4a5 5 0 0 1-5 5h-5z"/>,
  person: <><circle cx="12" cy="8" r="3.5"/><path d="M5 21v-1.7a4.5 4.5 0 0 1 4.5-4.5h5a4.5 4.5 0 0 1 4.5 4.5V21"/></>,
  activity: <path d="M2 13h4l3-6 5 10 4-7 2 3h2"/>,
  bell: <path d="M10 20a2.5 2.5 0 0 0 4 0M5 17h14l-2-3V9a5 5 0 0 0-10 0v5z"/>,
  arrow: <path d="M4 12h15m-6-6 6 6-6 6"/>,
  chevron: <path d="m9 6 6 6-6 6"/>,
  down: <path d="m6 9 6 6 6-6"/>,
} satisfies Record<string, ReactNode>

export function FlowIcon({ name }: { name: keyof typeof paths }) {
  return <svg aria-hidden="true" focusable="false" viewBox="0 0 24 24" width="24" height="24"
    fill="none" stroke="currentColor" strokeWidth="1.75" strokeLinecap="round" strokeLinejoin="round">{paths[name]}</svg>
}
