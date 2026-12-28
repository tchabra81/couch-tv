import { useState } from "preact/hooks"
import * as S from "../data/store"
import * as X from "../data/xtream"
import { library } from "../data/library"
import { Mark } from "../ui/icons"

export function Login() {
  const [server, setServer] = useState("http://4kliveiptv.net:25461")
  const [username, setUsername] = useState("")
  const [password, setPassword] = useState("")
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const submit = async (e: Event) => {
    e.preventDefault()
    const acc = { server: X.normalizeServer(server), username: username.trim(), password: password.trim() }
    if (!acc.server || !acc.username || !acc.password) return setError("Fill in all three boxes.")
    if (acc.server === "http://demo") acc.server = "demo"
    setBusy(true)
    setError(null)
    try {
      const info = await X.login(acc)
      if (info.status && !/active/i.test(info.status)) throw new Error(`This account shows as "${info.status}". Check with your provider.`)
      await library.clear()
      S.account.set(acc)
      if (info.maxConnections > 0) S.settings.set({ maxConnections: info.maxConnections })
    } catch (err) {
      setError((err as Error).message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <div class="center-page">
      <form class="login" onSubmit={submit}>
        <div class="brand"><Mark size={36} /> Couch TV</div>
        <div class="h1" style={{ fontSize: 24 }}>Sign in to your provider</div>
        <div class="muted" style={{ lineHeight: 1.5, marginTop: -6 }}>Use the login details from your IPTV provider. They stay on this device.</div>
        <div class="field">
          <label for="server">Server address</label>
          <input id="server" value={server} onInput={(e) => setServer(e.currentTarget.value)} autoCapitalize="off" autoCorrect="off" spellcheck={false} inputMode="url" />
        </div>
        <div class="field">
          <label for="user">Username</label>
          <input id="user" value={username} onInput={(e) => setUsername(e.currentTarget.value)} autoCapitalize="off" autoCorrect="off" spellcheck={false} autoComplete="username" />
        </div>
        <div class="field">
          <label for="pass">Password</label>
          <input id="pass" type="password" value={password} onInput={(e) => setPassword(e.currentTarget.value)} autoComplete="current-password" />
        </div>
        {error && <div class="error">{error}</div>}
        <button class="btn primary" type="submit" disabled={busy} style={{ justifyContent: "center", height: 50, marginTop: 6 }}>{busy ? "Signing in…" : "Sign in"}</button>
      </form>
    </div>
  )
}
