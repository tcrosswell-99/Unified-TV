Unified TV launcher to sign (io.unifiedtv.launcher)

UnifiedTV-Launcher.apk in this download is TEST-SIGNED: GitHub CI signed it with a throwaway key that existed only
for this one run. Do not install it on a TV as it is. Installed first, it could never be updated by the launcher you
sign, and it would not update the one you already have.

Re-sign it on your own PC with your durable Unified TV key, then install the signed copy (it keeps the settings of the
launcher already on the TV). The key and its password never go on GitHub. In PowerShell, from your copy of the
repository:

  tools\venv\Scripts\python preview\tools\sign_launcher.py <this folder>\UnifiedTV-Launcher.apk --out $HOME\UnifiedTV-updates\signed

Step by step, including the first switch from the review build: docs/SIGNING.md, "Signing the launcher on your PC".

Check the download first: Get-FileHash -Algorithm SHA256 UnifiedTV-Launcher.apk must match its line in SHA256SUMS.txt.
manifest-launcher.txt is the launcher's manifest as built (its Home entry ships switched off).
