import { useState } from "preact/hooks"
import * as S from "../data/store"
import { AVATAR_COLORS, Avatar, useStore } from "../ui/common"
import { Icon } from "../ui/icons"
import { nav } from "../ui/nav"

export function profileMenu(p: S.Profile) {
  nav.sheet({
    title: p.name,
    items: [
      { label: "Rename", run: () => nav.ask({ title: "Rename profile", value: p.name, okLabel: "Save", onOk: (v) => S.renameProfile(p.id, v) }) },
      { label: "Change color", run: () => nav.sheet({ title: "Pick a color", items: AVATAR_COLORS.map((_, i) => ({ label: ["Red", "Blue", "Green", "Orange", "Purple", "Teal", "Pink", "Olive"][i], checked: p.color === i, run: () => S.recolorProfile(p.id, i) })) }) },
      ...(S.profiles().length > 1
        ? [{ label: "Delete profile", run: () => nav.sheet({ title: `Delete ${p.name}?`, message: "Their favorites, My List and history go with it, on every synced device.", items: [{ label: "Delete", run: () => S.deleteProfile(p.id) }, { label: "Cancel", run: () => {} }] }) }]
        : []),
    ],
  })
}

export function addProfileFlow(then?: (p: S.Profile) => void) {
  if (S.profiles().length >= 6) return nav.toast("Up to 6 profiles.")
  nav.ask({ title: "New profile", placeholder: "Name", okLabel: "Add", onOk: (v) => then?.(S.addProfile(v)) })
}

/** "Who's watching?" — shown at launch when there's more than one profile, and from Settings. */
export function ProfilePicker({ manage = false, onDone }: { manage?: boolean; onDone?: () => void }) {
  useStore()
  const [editing, setEditing] = useState(manage)
  const list = S.profiles()
  const pick = (p: S.Profile) => {
    if (editing) return profileMenu(p)
    S.switchProfile(p.id)
    nav.chooseProfile(true)
    onDone?.()
  }
  return (
    <div class="center-page" style={{ background: "var(--bg)", zIndex: 40 }}>
      <div style={{ textAlign: "center" }}>
        <div class="h1" style={{ fontSize: 36 }}>{editing ? "Manage profiles" : "Who's watching?"}</div>
        <div class="profiles">
          {list.map((p) => (
            <button class="profile" key={p.id} onClick={() => pick(p)} onContextMenu={(e) => (e.preventDefault(), profileMenu(p))}>
              <div style={{ position: "relative" }}>
                <Avatar profile={p} size={108} />
                {editing && <span style={{ position: "absolute", inset: 0, display: "grid", placeItems: "center", background: "rgba(0,0,0,.45)", borderRadius: "50%" }}><Icon.edit width={30} height={30} /></span>}
              </div>
              {p.name}
            </button>
          ))}
          {list.length < 6 && (
            <button class="profile" onClick={() => addProfileFlow()}>
              <span class="avatar" style={{ width: 108, height: 108, background: "var(--surface-2)", color: "var(--mid)" }}><Icon.plus width={40} height={40} /></span>
              Add profile
            </button>
          )}
        </div>
        <div style={{ marginTop: 40, display: "flex", gap: 10, justifyContent: "center" }}>
          {manage ? (
            <button class="btn primary" onClick={() => (onDone ? onDone() : nav.pop())}>Done</button>
          ) : (
            <button class="btn" onClick={() => setEditing(!editing)}>{editing ? "Done" : "Manage profiles"}</button>
          )}
        </div>
      </div>
    </div>
  )
}
