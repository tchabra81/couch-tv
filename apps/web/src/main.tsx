import { render } from "preact"
import "./styles.css"
import { App } from "./ui/App"
import { startSync } from "./data/sync"

startSync()
render(<App />, document.getElementById("app")!)
