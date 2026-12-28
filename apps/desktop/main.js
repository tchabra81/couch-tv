// Couch TV for Windows: the shared app in a window of its own.
// Web security is off because IPTV providers don't send the headers a browser page would need
// to read their channel lists and play their streams. The window only ever loads the app's own files.
const { app, BrowserWindow, Menu, shell } = require("electron")
const path = require("path")

app.commandLine.appendSwitch("autoplay-policy", "no-user-gesture-required")
Menu.setApplicationMenu(null)

if (!app.requestSingleInstanceLock()) app.quit()

let win = null

function create() {
  win = new BrowserWindow({
    width: 1440,
    height: 900,
    minWidth: 900,
    minHeight: 600,
    backgroundColor: "#07080B",
    title: "Couch TV",
    icon: path.join(__dirname, "web", "icon.png"),
    autoHideMenuBar: true,
    show: false,
    webPreferences: { webSecurity: false, contextIsolation: true, nodeIntegration: false, sandbox: true, backgroundThrottling: false },
  })
  win.once("ready-to-show", () => win.show())
  win.loadFile(path.join(__dirname, "web", "index.html"))

  // Links to other sites open in the normal browser; the app never navigates away from itself.
  win.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:/.test(url)) void shell.openExternal(url)
    return { action: "deny" }
  })
  win.webContents.on("will-navigate", (e, url) => {
    if (!url.startsWith("file:")) e.preventDefault()
  })
  // F11 for full screen, like a browser.
  win.webContents.on("before-input-event", (e, input) => {
    if (input.type === "keyDown" && input.key === "F11") {
      win.setFullScreen(!win.isFullScreen())
      e.preventDefault()
    }
  })
  win.on("closed", () => (win = null))
}

app.on("second-instance", () => {
  if (win) {
    if (win.isMinimized()) win.restore()
    win.focus()
  }
})
app.whenReady().then(create)
app.on("window-all-closed", () => app.quit())
