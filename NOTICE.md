# Notices

FilmForge is distributed under the GNU General Public License v3.0 (see LICENSE).

Parts of the source were first released under the MIT License. Its copyright and
permission notice is kept here, as that license requires.

```
MIT License

Copyright (c) 2026 FilmForge contributors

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

The Android app bundles Schibsted Grotesk, Newsreader and DM Mono under the SIL Open Font License 1.1.
See `android/app/src/main/assets/licenses/`.

The Android app's AI Framer bundles these models in `android/app/src/main/assets/models`:

- NanoDet-Plus object detector, Apache 2.0, from OpenCV Zoo.
- YuNet face detector, MIT, copyright Shiqi Yu, from OpenCV Zoo.
- U²-Net-p salient object model, Apache 2.0, by Xuebin Qin et al.

YuNet and U²-Net-p are modified here: their fixed input sizes are reduced to 320 and 224 px.

They run with ONNX Runtime (MIT, copyright Microsoft). Licence texts are in `android/app/src/main/assets/licenses/`.
