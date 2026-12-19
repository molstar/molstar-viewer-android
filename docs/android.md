# Using the Android app

The Viewer interface and scientific workflows are upstream Mol*. Use the [Mol* Viewer documentation](https://molstar.org/viewer-docs/) and [Mol* cheat sheet](https://molstar.org/viewer-docs/mol_-cheat-sheet/) for navigation, selections, representations, measurements, sessions, and display controls.

This document covers only Android-specific behavior.

## Opening files

Files can enter the app through:

1. **Open with** from an Android file manager;
2. Android **Share** for one or more files;
3. Mol*'s **Open File** control inside the Viewer.

The Android host passes each file's original name and MIME type to Mol* as a browser `File` when available. Mol* handles format recognition, decompression, topology/trajectory pairing, and visualization.

**Open with** and **Share** accept chemical data, common scientific MIME types, gzip and ZIP archives, plain text, and generic binary files. File managers can also open local files with no MIME type. If a provider assigns an unrelated type and Mol* is missing from the chooser, use **Open Files** inside Mol*.

For files opened or shared from another app, the Viewer can recover a missing filename from the URI. A specific MIME type can restore a missing extension. For example, `chemical/x-pdb` on a file called `42` produces `42.pdb`. A generic type such as `application/octet-stream` cannot identify the data. Keep the full name, including both extensions in `model.cif.gz`.

Select related files together in the Android picker or share them as one batch. Each file keeps its own metadata. A shared MIME type only supplies missing information for a single file.

Open a saved session (`.molj` or `.molx`) on its own. When opening from Android, the app checks the batch before loading and asks you to separate sessions from other files. After restoring the session, you can add structures.

## Touch controls

Mol* handles the canvas directly. Touch gestures such as one-finger rotation, two-finger translation, and pinch zoom follow the upstream Viewer documentation.

## Local and network data

Local files are copied into an app-private temporary transport area before they are passed to the Viewer. Mol* features that fetch structures or external resources can still use the network when invoked.

## Android-specific recovery

- A blank Viewer should surface a native recovery dialog. Try **Reload**, then include **Diagnostics** when reporting a persistent failure.
- Mol*'s file button requires an available Android system document picker.
- Report controls overlapping system bars with the device model, Android version, orientation, and a screenshot.

Sideloaded APKs can trigger an unknown-app prompt or Play Protect scan. Do not install a package that Android explicitly identifies as harmful, blocked, or removed.
