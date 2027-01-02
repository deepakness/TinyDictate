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
const FLOATING_BUTTON_SERVICE_NAME = 'expo.modules.tinyasr.bubble.FloatingButtonService';
const FILE_SERVICE_NAME = 'expo.modules.tinyasr.file.AudioTranscriptionService';
const SHERPA_AAR_REL_PATH =
  '../../modules/tinyasr-native/android/libs/sherpa-onnx-static-link-onnxruntime-2.0.4.aar';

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
      'android.permission.FOREGROUND_SERVICE',
      'android.permission.FOREGROUND_SERVICE_DATA_SYNC',
      'android.permission.POST_NOTIFICATIONS',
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
      return ![
        IME_SERVICE_NAME,
        RECOG_SERVICE_NAME,
        FILE_SERVICE_NAME,
        FLOATING_BUTTON_SERVICE_NAME,
      ].includes(name);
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

    // 3. Foreground service for long offline audio file transcriptions
    mainApp.service.push({
      $: {
        'android:name': FILE_SERVICE_NAME,
        'android:exported': 'false',
        'android:foregroundServiceType': 'dataSync',
      },
    });

    // 4. Floating button (AccessibilityService). Google Play only accepts it after a declaration and a
    // video in Play Console, so the Play build leaves it out until those are approved.
    if (process.env.EXPO_PUBLIC_STORE !== 'play') {
      mainApp.service.push({
        $: {
          'android:name': FLOATING_BUTTON_SERVICE_NAME,
          'android:label': '@string/td_button_service_label',
          'android:permission': 'android.permission.BIND_ACCESSIBILITY_SERVICE',
          'android:enabled': '@bool/td_floating_button_supported',
          'android:exported': 'true',
        },
        'intent-filter': [
          {
            action: [
              { $: { 'android:name': 'android.accessibilityservice.AccessibilityService' } },
            ],
          },
        ],
        'meta-data': [
          {
            $: {
              'android:name': 'android.accessibilityservice',
              'android:resource': '@xml/td_floating_button_service',
            },
          },
        ],
      });
    }

    // 5. Share Sheet intent-filter on MainActivity so users can share WhatsApp/Telegram voice notes
    const mainActivity = (mainApp.activity || []).find(
      (a) => a.$?.['android:name'] === '.MainActivity'
    );
    if (mainActivity) {
      mainActivity['intent-filter'] = (mainActivity['intent-filter'] || []).filter((f) => {
        const actions = (f.action || []).map((a) => a.$?.['android:name']);
        return !actions.includes('android.intent.action.SEND');
      });
      mainActivity['intent-filter'].push({
        action: [{ $: { 'android:name': 'android.intent.action.SEND' } }],
        category: [{ $: { 'android:name': 'android.intent.category.DEFAULT' } }],
        data: [
          { $: { 'android:mimeType': 'audio/*' } },
          { $: { 'android:mimeType': 'application/ogg' } },
        ],
      });
    }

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

function withTinyDictateSherpaAar(config) {
  return withAppBuildGradle(config, (cfg) => {
    let gradle = cfg.modResults.contents;
    if (gradle.includes(SHERPA_AAR_REL_PATH)) return cfg;
    const depPattern = /dependencies \{\n/;
    if (!depPattern.test(gradle)) {
      throw new Error('withTinyDictate: dependencies block not found in android/app/build.gradle');
    }
    gradle = gradle.replace(
      depPattern,
      `dependencies {\n    implementation files('${SHERPA_AAR_REL_PATH}')\n`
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
  config = withTinyDictateSherpaAar(config);
  return config;
};
