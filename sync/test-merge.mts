import { merge, empty } from "./netlify/functions/merge.mts"
import assert from "node:assert"

const tv = { v: 1 as const, profiles: { t: 10, v: [{ id: "main", name: "Ty", color: 0 }] }, p: {
  main: { favorites: { t: 5, v: ["a"] }, watched: { t: 3, v: ["MOVIE:1"] }, progress: { "MOVIE:2": { t: 7, pos: 100, dur: 1000 } } } } }
const phone = { v: 1 as const, profiles: { t: 20, v: [{ id: "main", name: "Ty", color: 0 }, { id: "p1", name: "Guest", color: 1 }] }, p: {
  main: { favorites: { t: 8, v: ["a", "b"] }, watched: { t: 9, v: ["MOVIE:3"] }, progress: { "MOVIE:2": { t: 6, pos: 50, dur: 1000 }, "MOVIE:4": { t: 9, del: true } } },
  p1: { favorites: { t: 1, v: [] } } } }
const m = merge(merge(empty(), tv), phone)
assert.deepEqual(m.profiles?.v.map((p) => p.id), ["main", "p1"])
assert.deepEqual((m.p.main.favorites as any).v, ["a", "b"])
assert.deepEqual(new Set((m.p.main.watched as any).v), new Set(["MOVIE:1", "MOVIE:3"]))
assert.equal(m.p.main.progress!["MOVIE:2"].pos, 100)
assert.equal(m.p.main.progress!["MOVIE:4"].del, true)
// delete a profile later
const del = merge(m, { v: 1, profiles: { t: 30, v: [{ id: "main", name: "Ty", color: 0 }] }, deleted: { p1: 30 }, p: {} })
assert.equal(del.p.p1, undefined)
assert.deepEqual(del.profiles?.v.map((p) => p.id), ["main"])
// an old device that still has p1 doesn't bring it back
const stale = merge(del, phone)
assert.equal(stale.p.p1, undefined)
console.log("merge tests passed")
