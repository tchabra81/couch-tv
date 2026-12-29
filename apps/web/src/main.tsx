import { render } from "preact"
import "./styles.css"
import { App } from "./ui/App"
import { checkTmdb } from "./data/tmdb"
import { startSync } from "./data/sync"

startSync()
void checkTmdb()
render(<App />, document.getElementById("app")!)
