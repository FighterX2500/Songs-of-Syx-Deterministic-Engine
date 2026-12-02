# Third-party notices

SOSDET adapts ideas and, from SOS-32 on, some code from the projects below. Each is used under its license, reproduced here.

## songs-of-syx-multiplayer

https://github.com/timjrobinson/songs-of-syx-multiplayer

Used for: its catalogue of desync causes and fixes (SOS-32), its map of player actions to the simulation methods they call (docs/sync-coverage.md, AutoSyncTable.java; SOS-34), and code adapted from it where a file says so.

```
MIT License

Copyright (c) 2026 Tim Robinson

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## SyxSpeed

SyxSpeed - Faster Simulation, by halby (Steam Workshop mod for Songs of Syx 0.71). Roadmap: https://halbystarcraft.github.io/syxspeed-roadmap

Used for: its speed techniques, ported into SOSDET's patches with changes for lockstep (SOSDET plan 0023): the path heap's order (patch `36-path-heap`, SOS-106) the flat-array component search (patch `37-comp-search`, `sosdet.game.CompHeap`), the exact search caches (`sosdet.game.NearestCache` from `SyxNearestCache`, `sosdet.game.FillCache` from `SyxFillCache`, patch `38-search-version`), the destination and presence lookups hoisted (patches 37 and 38) and the save written whole before it replaces the old one (patch `39-save-safe`), adapted from the 2026-11-25 build. Each ported piece names its source class. SyxSpeed's own game classes are halby's modified copies of Gamatron's sources and fall under the Game Modding License, as SOSDET's patches do.

