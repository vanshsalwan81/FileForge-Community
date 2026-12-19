# FileForge Community

**FileForge Community** is a free, offline-first Android file utility app built with Kotlin and Jetpack Compose. File conversion and editing are performed locally on the device. The optional **Support us** button opens the creator's Razorpay payment page in a browser.

- **Edition:** One free Community edition
- **Platform:** Android
- **UI:** Kotlin + Jetpack Compose
- **Application ID:** `com.fileforge.app.community`
- **Distribution plan:** GitHub
- **Accounts / ads:** No account requirement and no ads
- **Payments:** Optional voluntary support only; no features are locked behind payment

> This README describes the features present in this project snapshot. The project still needs a successful Android Studio build and device regression testing before it should be described as a release-ready build.

## Features

### Image conversion — main Image section

- Convert between PNG, JPG and WEBP.
- Batch image conversion.
- Original source files are not modified; outputs are saved separately.

### Image Toolkit 2.0 — separate menu destination

- **Compress / optimize:** Re-encodes an image with a quality setting where supported. Size reduction is best-effort and is not guaranteed for every image.
- **Resize:** Set output width and height in pixels. Each dimension is limited to 12,000 pixels.
- **Rotate:** Export a rotated copy at 90°, 180° or 270°.
- **Grayscale:** Export a grayscale copy.
- **Remove EXIF metadata:** Re-encodes the exported copy without the source EXIF metadata.
- The original image remains unchanged.
- PNG is lossless; the JPEG/WEBP quality slider does not make PNG compression lossy.

### Audio tools

- Extract audio from video to M4A.
- Extract audio from video to MP3, with 128, 192, 256 and 320 kbps encoder options.
- Convert supported audio inputs to standard 16-bit PCM WAV.
- Supported inputs depend on Android's available media codecs and decoders.

### Video tools

- Convert supported video files to MP4.
- Re-encoding uses Android media codecs. Supported input formats and results depend on the device.

### ZIP tools

- Create ZIP archives from selected files.
- Extract ZIP archives to a user-selected folder.
- Extraction includes path-traversal protection and entry-count / extraction-size safeguards.

### PDF tools — main PDF section

- Create a PDF from selected images.
- Merge multiple PDF files.
- Split a PDF into separate one-page PDF files.
- Rotate all pages by 90°.
- Re-save / optimize a PDF.
- Re-saving may remove some structural overhead, but **a smaller output file is not guaranteed**. The optimizer does not intentionally rasterize pages or lower image quality.

### PDF Toolkit 2.0 — separate menu destination

- **Delete selected pages:** Enter comma-separated page numbers, such as `1,3,5`.
- **Reorder pages:** Enter the complete page order, such as `3,1,2`. Every page must be listed exactly once.
- **Rotate selected pages:** Rotate selected pages by 90°, 180° or 270°.
- **Add watermark:** Add text to every page. Watermarks are limited to 60 basic English characters.
- Page editing and watermark operations support PDFs with up to 300 pages.
- Each operation creates a separate output file; the original PDF is not modified.

PDF operations use PdfBox-Android (Apache-2.0) and run on-device.

### Batch conversion

Batch conversion is available in the Image, Audio and Video sections. Select multiple input files, choose an output folder, and the app processes files sequentially. A failure on one file does not stop later files in the batch.

Initial safety limits:

| Category | Maximum files | Maximum per file | Maximum total |
|---|---:|---:|---:|
| Images | 50 | 25 MB | 250 MB |
| Audio | 15 | 100 MB | 500 MB |
| Video | 5 | 500 MB | 1 GB |

File sizes are read from Android's content provider. Files with unknown sizes are rejected. Output names are sanitized and suffixed with `_converted`; originals are not modified. These are initial limits and should be validated across different Android devices.

## Support us

FileForge Community is free to use. The app includes an optional **Support us** button that opens:

**https://razorpay.me/@vanshsalwan**

- Contributions are voluntary.
- Payments are handled on Razorpay's hosted page, outside the app.
- The app does not collect payment details or embed Razorpay API secrets.
- Supporting the project does not unlock features or provide paid benefits.
- An internet connection and Razorpay availability are required to make a contribution. File conversion tools remain on-device.

## Privacy and permissions

- File conversion and editing are designed to run locally on the device; selected files are not uploaded by these tools.
- Android's Storage Access Framework and Photo Picker are used for user-selected files and output folders where applicable.
- The Razorpay support link opens an external hosted payment page and therefore requires network access.
- The app's root detection is best-effort only. It should not be treated as tamper-proof security.
- The app includes encrypted local quota-storage code, but Community conversions are not limited by a quota.

Review `app/src/main/AndroidManifest.xml` and the source code when assessing permissions and privacy for a release.

## Build

1. Open the project folder in Android Studio.
2. Allow Gradle Sync to complete.
3. Select the `communityDebug` or `communityRelease` build variant, if available.
4. Build and install the debug APK on a test device.
5. Configure your own release signing key before creating a release APK or AAB.

Do not commit signing keys, passwords, local SDK paths, or other secrets to GitHub.

## Recommended pre-release testing

- Test PNG, JPG and WEBP conversion with small and large images.
- Test each Image Toolkit operation and compare the exported copy with the original.
- Test audio extraction, WAV conversion and MP4 conversion using several source formats.
- Test ZIP creation and extraction, including malformed or unusually large archives.
- Test PDF image creation, merge, split, rotate-all and re-save.
- Test PDF page deletion, reordering, selected-page rotation and watermarking.
- Test batch processing at and below the documented file-count and size limits.
- Test the Support us button and confirm the Razorpay page identifies the intended recipient. Verify any test contribution in the Razorpay dashboard before public release.
- Test on more than one Android version/device if possible.

## Licensing

The MP3 encoder dependency currently used is `com.github.naman14:TAndroidLame:1.1`. Its upstream project declares **GPL-3.0**. This dependency has not been replaced. Before distributing binaries, review the applicable GPL obligations and ensure the source distribution and notices are compliant.

PdfBox-Android is identified as Apache-2.0 in the project. Preserve its licence and notices. Review all direct and transitive dependency licences before publishing.

See [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) and the `LICENSES/` directory. Do not assume that the app as a whole has a settled licence until the project licence and all dependency obligations have been reviewed.

## Current development status

This is the current Community feature snapshot, including the separate Image Toolkit 2.0 and PDF Toolkit 2.0 destinations and the optional Razorpay support link. The archive itself should be built and tested in Android Studio; ZIP integrity alone does not establish that the Android project compiles or that every feature works on every device.
