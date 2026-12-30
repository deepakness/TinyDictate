const fs = require('fs');
const path = require('path');
const {
  withAndroidManifest,
  withAppBuildGradle,
  withDangerousMod,
  withGradleProperties,
  AndroidConfig,
} = require('expo/config-plugins');

const IME_SERVICE_NAME = 'expo.modules.tinyasr.ime.TinyDictateImeService';
const RECOG_SERVICE_NAME = 'expo.modules.tinyasr.recognition.TinyDictateRecognitionService';

function withTinyDictateManifest(config) {
  return withAndroidManifest(config, (cfg) => {
    const manifest = cfg.modResults;

    // Ensure required permissions without duplicating entries from app.json
    const existingPerms = new Set(
      (manifest.manifest['uses-permission'] || []).map((p) => p.$?.['android:name'])
    );
    for (const perm of [
      'android.permission.RECORD_AUDIO',
      'android.permission.INTERNET',
      'android.permission.VIBRATE',
    ]) {
      if (!existingPerms.has(perm)) {
        AndroidConfig.Permissions.addPermission(manifest, perm);
      }
    }

    const mainApp = AndroidConfig.Manifest.getMainApplicationOrThrow(manifest);
    mainApp.$ = mainApp.$ || {};
    mainApp.$['android:allowBackup'] = 'false';
    mainApp.service = mainApp.service || [];

    // Remove any previous copies to keep prebuild idempotent
    mainApp.service = mainApp.service.filter((s) => {
      const name = s.$?.['android:name'];
      return name !== IME_SERVICE_NAME && name !== RECOG_SERVICE_NAME;
    });

    // 1. Voice Keyboard (InputMethodService)
    mainApp.service.push({
      $: {
        'android:name': IME_SERVICE_NAME,
        'android:label': 'TinyDictate Voice',
        'android:permission': 'android.permission.BIND_INPUT_METHOD',
        'android:exported': 'true',
      },
      'intent-filter': [
        {
          action: [{ $: { 'android:name': 'android.view.InputMethod' } }],
        },
      ],
      'meta-data': [
        {
          $: {
            'android:name': 'android.view.im',
            'android:resource': '@xml/tinyasr_ime_method',
          },
        },
      ],
    });

    // 2. System Speech Engine (RecognitionService)
    mainApp.service.push({
      $: {
        'android:name': RECOG_SERVICE_NAME,
        'android:label': 'TinyDictate Offline Speech',
        'android:exported': 'true',
      },
      'intent-filter': [
        {
          action: [{ $: { 'android:name': 'android.speech.RecognitionService' } }],
          category: [{ $: { 'android:name': 'android.intent.category.DEFAULT' } }],
        },
      ],
      'meta-data': [
        {
          $: {
            'android:name': 'android.speech',
            'android:resource': '@xml/tinyasr_recognition_service',
          },
        },
      ],
    });

    return cfg;
  });
}

function withTinyDictateResources(config) {
  return withDangerousMod(config, [
    'android',
    async (cfg) => {
      const projectRoot = cfg.modRequest.projectRoot;
      const platformRoot = cfg.modRequest.platformProjectRoot;
      const androidPackage = cfg.android?.package || 'com.tinydictate.app';

      // Write IME & RecognitionService XML metadata
      const xmlDir = path.join(platformRoot, 'app', 'src', 'main', 'res', 'xml');
      fs.mkdirSync(xmlDir, { recursive: true });

      const imeXml = `<?xml version="1.0" encoding="utf-8"?>
<input-method xmlns:android="http://schemas.android.com/apk/res/android"
    android:settingsActivity="${androidPackage}.MainActivity"
    android:supportsSwitchingToNextInputMethod="true">
    <subtype
        android:label="TinyDictate Offline Voice"
        android:imeSubtypeLocale=""
        android:imeSubtypeMode="voice"
        android:isAuxiliary="false"
        android:overridesImplicitlyEnabledSubtype="true" />
</input-method>
`;
      fs.writeFileSync(path.join(xmlDir, 'tinyasr_ime_method.xml'), imeXml, 'utf8');

      const recogXml = `<?xml version="1.0" encoding="utf-8"?>
<recognition-service xmlns:android="http://schemas.android.com/apk/res/android"
    android:settingsActivity="${androidPackage}.MainActivity" />
`;
      fs.writeFileSync(path.join(xmlDir, 'tinyasr_recognition_service.xml'), recogXml, 'utf8');

      // Models are downloaded on-demand during onboarding rather than bundled into the APK
      const dstAssetsDir = path.join(platformRoot, 'app', 'src', 'main', 'assets', 'tinyasr_models');
      if (fs.existsSync(dstAssetsDir)) {
        fs.rmSync(dstAssetsDir, { recursive: true, force: true });
      }

      return cfg;
    },
  ]);
}

function withTinyDictateGradleProps(config) {
  return withGradleProperties(config, (cfg) => {
    const overrides = {
      // R8 runs out of memory with the template's defaults.
      'org.gradle.jvmargs': '-Xmx4096m -XX:MaxMetaspaceSize=1024m',
      reactNativeArchitectures: 'arm64-v8a',
      'android.enableMinifyInReleaseBuilds': 'true',
      'android.enableShrinkResourcesInReleaseBuilds': 'true',
      'android.enablePngCrunchInReleaseBuilds': 'true',
      'android.enableBundleCompression': 'true',
    };
    cfg.modResults = cfg.modResults.filter(
      (item) => !(item.type === 'property' && Object.prototype.hasOwnProperty.call(overrides, item.key))
    );
    for (const [key, value] of Object.entries(overrides)) {
      cfg.modResults.push({ type: 'property', key, value });
    }
    return cfg;
  });
}

// Signs release builds with your own key when TINYDICTATE_STORE_FILE and friends are set, as Gradle
// properties or as ORG_GRADLE_PROJECT_* environment variables. Otherwise the debug key is used.
function withTinyDictateSigning(config) {
  return withAppBuildGradle(config, (cfg) => {
    let gradle = cfg.modResults.contents;
    if (gradle.includes('TINYDICTATE_STORE_FILE')) return cfg;

    const replaceOnce = (pattern, replacement) => {
      if (!pattern.test(gradle)) {
        throw new Error(`withTinyDictate: ${pattern} not found in android/app/build.gradle`);
      }
      gradle = gradle.replace(pattern, replacement);
    };
    replaceOnce(
      /signingConfigs \{\n/,
      `signingConfigs {
        if (project.hasProperty('TINYDICTATE_STORE_FILE')) {
            release {
                storeFile file(TINYDICTATE_STORE_FILE)
                storePassword TINYDICTATE_STORE_PASSWORD
                keyAlias TINYDICTATE_KEY_ALIAS
                keyPassword TINYDICTATE_KEY_PASSWORD
            }
        }
`
    );
    replaceOnce(
      /(buildTypes \{[\s\S]*?\n        release \{[\s\S]*?)signingConfig signingConfigs\.debug/,
      '$1signingConfig signingConfigs.findByName("release") ?: signingConfigs.debug'
    );
    cfg.modResults.contents = gradle;
    return cfg;
  });
}

module.exports = function withTinyDictate(config) {
  config = withTinyDictateManifest(config);
  config = withTinyDictateResources(config);
  config = withTinyDictateGradleProps(config);
  config = withTinyDictateSigning(config);
  return config;
};
