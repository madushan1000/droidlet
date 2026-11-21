prebuilt_android_all_jar = files('android-all-17.jar')

framework_dex_only = custom_target(
  'framework-dec-only.jar',
  build_by_default: true,
  input: [prebuilt_android_all_jar],
  output: 'framework-dec-only.jar',
  command: [
    d8,
    '--min-api', '35',
    '--output', '@OUTPUT@',
    '@INPUT@',
  ],
)

framework_resources = custom_target(
  'framework-resources.jar',
  build_by_default: true,
  input: [prebuilt_android_all_jar],
  output: 'framework-resources.jar',
  command: [
    'sh',
    '-c', 'cp @INPUT@ @OUTPUT@ && zip -q -d @OUTPUT@ *.class res/* AndroidManifest.xml resources.arsc',
  ],
)

# android.content.type.DefaultMimeMapFactory loads /res/*.mime.types from the
# boot classpath (the real framework.jar bundles mimemap-res.jar).  The generic
# framework jar strips all res/ entries, so keep only the MIME tables and merge
# them back into framework-hostdex.jar.  Without them the first MimeTypeMap
# lookup throws and Gecko's JNI wrapper aborts with MOZ_CRASH("JNI exception").
framework_mimemap = custom_target(
  'mimemap-resources.jar',
  build_by_default: true,
  input: [prebuilt_android_all_jar],
  output: 'mimemap-resources.jar',
  command: [
    'sh',
    '-c', 'out=$(realpath -m @OUTPUT@) && mkdir -p @OUTDIR@/mimemap && unzip -q -o @INPUT@ "res/*.mime.types" -d @OUTDIR@/mimemap && cd @OUTDIR@/mimemap && zip -q -r "$out" res',
  ],
)

framework_hostdex = custom_target(
  'framework-hostdex.jar',
  build_by_default: true,
  input: [framework_dex_only, framework_resources, framework_mimemap],
  output: 'framework-hostdex.jar',
  command: [zipmerge, '@OUTPUT@', '@INPUT0@', '@INPUT1@', '@INPUT2@'],
  install: true,
  install_dir: 'framework',
)

framework_res_apk = custom_target(
  'framework-res.apk',
  build_by_default: true,
  input: [prebuilt_android_all_jar],
  output: 'framework-res.apk',
  command: [
    'sh',
    '-c', 'unzip -q -o @INPUT@ res/**/** AndroidManifest.xml resources.arsc && zip -q -r @OUTPUT@ res/* AndroidManifest.xml resources.arsc',
  ],
  install: true,
  install_dir: 'framework',
)

# Optional WebView provider.  The APK is a large, downloaded AOSP/Chromium
# artifact (see prebuilts/webview/README.md); install it only when present so
# a plain checkout still builds and installs.
prebuilts_fs = import('fs')
if prebuilts_fs.exists('webview/webview.apk')
  install_data(
    'webview/webview.apk',
    install_dir: get_option('datadir') / 'droidlet/webview',
  )
endif

# Optional microG GmsCore package (see prebuilts/microg/README.md).
if prebuilts_fs.exists('microg/gmscore.apk')
  install_data(
    'microg/gmscore.apk',
    install_dir: get_option('datadir') / 'droidlet/microg',
  )
endif
