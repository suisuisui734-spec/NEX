# Third-party notices

## Winlator-App X11 server and OpenGL ES display components

NEX's desktop display build imports the X11 server, X11 protocol handlers, window model, GLES renderer, and associated native support code from [brunodev85/winlator-app](https://github.com/brunodev85/winlator-app), pinned to commit `f8a211ce7fd776de9a2642b45d166016876eaa86`.

This source is licensed under the GNU Lesser General Public License v2.1 (LGPL-2.1). The build script `tools/vendor_winlator_xserver.py` adapts its application host interface and places generated source under ignored build paths. The upstream license text is included in the APK assets at `THIRD_PARTY_LICENSES/Winlator-App-LICENSE.txt`. NEX's launcher, runtime pack manager, Wine/Box64 process integration, and Mali capability policy remain separate code.
