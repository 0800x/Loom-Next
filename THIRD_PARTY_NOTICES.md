# Third-party notices and source provenance (Loom Next)

Loom Next includes the genuine upstream Telegram Android client derived from the exact Telegram baseline `4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7`, original Loom protocol/MLS/DTN source material, and separately isolated native media candidates. Retain the original Telegram license file and per-file copyright/attribution notices and original Loom GPL-3.0-only source notices. This source inventory is not a determination of license compatibility or final distribution readiness.

Exact immutable pins, source provenance, original notices, reviewed dependencies and unresolved final APK corresponding-source/attribution requirements are listed in [Source provenance review](docs/SOURCE_PROVENANCE.md). The preserved third-party notice texts under `third_party/provenance-notices/` remain attributable to their original authors; the inventory does not imply a complete shipping notice bundle. No final release should be signed or distributed on the basis of this review alone.

## Loom-owned authentication dependencies

Bouncy Castle bcprov-jdk15to18 1.87, lightweight Ed25519 verification, [upstream license](https://www.bouncycastle.org/licence.html). Copyright (c) 2000 - 2026 The Legion of the Bouncy Castle Inc. (https://www.bouncycastle.org)

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

JUnit/Hamcrest are test-only. The original Telegram and Loom source attributions are preserved separately, and the genuine application includes original upstream implementation code. See the linked source provenance review for precise scope; runtime isolation does not imply exclusion from distribution.

## BIP39 English recovery dictionary
Source: https://github.com/bitcoin/bips/blob/master/bip-0039/english.txt, Git blob 942040ed50f7205cafc465496229128ba4f78e75. BIP39 specification authors Marek Palatinus, Pavol Rusnak, Aaron Voisine, Sean Bowe; BIP39 explicitly licensed MIT (https://github.com/bitcoin/bips/blob/master/bip-0039.mediawiki). The word list is reproduced for interoperable 24-word Loom recovery entropy. Encoding implementation is independent; no wallet/PBKDF2 derivation is used.

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the Software), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions: the above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software. THE SOFTWARE IS PROVIDED AS IS, WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
