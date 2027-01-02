package expo.modules.tinyasr.engine

/** Written by scripts/update-model-files.mjs. Do not edit by hand. */
internal object ModelFiles {
  /** Fixed versions, so a model only changes together with an app version that was tested with it. */
  const val GITHUB_COMMIT = "1aeee83863b9fd795a8b994965d379735dfdab67"
  const val HUGGING_FACE_COMMIT = "92e3cd22052e233b2eec70f91f5fafb6ceda338b"

  /** Models that changed since 1.4.3, which did not write down what it downloaded. */
  private val CHANGED = setOf<String>()

  /** Of the unpacked files: the mirrors pack some of them differently. */
  private val SHA256 = mapOf(
    "silero_vad.onnx" to "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31",
    "tinypar.tpar" to "0a1d94dd4580a67ba3a38946ff66681e2640bf02e411604410a12b6103896ac9",
    "tinylid.bin" to "fd4535843d26625a3267b5ca269e145007c62188da718672930bb409653e64bc",
    "en.tzf" to "23bdcaa1fa8d67162e9445edf5940ab615dd761c69729337292efb5453e732bb",
    "en-ru-uk.tzf" to "78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69",
    "hi-mr-ur.tzf" to "8b936c34c4aa1857425c016e5e304db87419129d3509835fd539ade5ddd4a133",
    "en-es-it-pt.tzf" to "93d31b5893148bc52012611ad0075fd84d1b51eee5b32bac8fca39fa1c8afdf3",
    "fr-de.tzf" to "18d414e8063fc51930fde88790432d1072043f8a23962c494371471d3cdbb4dc",
    "zh.tzf" to "77e634e6b16298862169df056b9f279dc9d4fd13f982eccc4f690c86a35e1bdd",
    "ar.tzf" to "9d7104277ee5cb5e6e2b66ad135ea1eea841ea43b1eb4108227e1ad47bcfaf41",
    "ja.tzf" to "a26b9d0a81371d26fd8bb53feff6488051496d9843da86a74f5838dc560b6da8",
    "ko.tzf" to "e35c44fd5da9f41daed7a7a2f18ef5cf3c00946a828de698258a28dce367dc4b",
    "ta-te-kn-ml.tzf" to "f00f25e36f8c93b2fa5dc013551082da6084efc23154eab9f60aaf35500659e4",
    "gu-bn-pa-si-or-as.tzf" to "51e11a0bd0b8f4d5ca1f5fd30211fb9f5f06e9de6a19a7a14af079e7c96bbab1",
    "bn.tzf" to "4ffebaba81f6b29ea4a17e36c7027469b582ef53bd813c640176db3418bb8d04",
    "id-ms.tzf" to "6cf71c6dff66da4e56b82cba4aa1b2042674cd3da3ba599e84e9fdf9b3533b3b",
    "tr-az.tzf" to "7026d94521e77c9a85daa14a24a5b255cb27fce9455de2bb4d1c92a3ff2cd3e6",
    "pl-cs-sk.tzf" to "85fe86f3c4dd21c290d8e564def1b3c0b45c92590a39f17baf3205d16189ca84",
    "nl-sv-no-da-is-af.tzf" to "e1e95c3cee91f2c3f812ef772588260b91312858924b791976af831baa1604be",
    "bg-sr-hr-bs-sl-mk.tzf" to "e368b3d48c6cf6d33f7b601eda3eed32c29240ac84ee03950daedcc41e4f9eb3",
    "vi.tzf" to "6c4f2ad58ad6444bae8c636c98d0ed6ef8305f266bac5769d948dcb366ade31f",
    "th-lo.tzf" to "2d80ed75a6ac3e7e7bf7a584f8ec3c879e82f100e5d0a5559147623e1764a42e",
    "fa.tzf" to "a80a02ad9ebf8d07b44ab748f7117a76406dab060b4db24d919095e4aab18d8e",
    "en-fa.tzf" to "35464d05b0f542c898a1194fb7d5abcb99f2743760abcf4dc48934e08a0583c8",
    "he.tzf" to "5e31c234cc34fa53237b0064ddf077f2d82379948b7897390817b63c9e6e02bf",
    "el.tzf" to "1812d4438bf59356ffc03658f2a6889b59a7dec00269f3735a0c7465e55c5c6a",
    "hu-fi-et.tzf" to "0195c174615b8ebf537631b4d7e701afccb4267fbca371d0db6b58ab89790566",
    "ro-sq.tzf" to "4e87e1938a0ec5c6e709c9e8188cb206e70c85abaa02097ce4ea2d7e6da335bf",
    "uz.tzf" to "1d792a998e99f902e9fb5222efcbf9c0672bcd933f7b547f796dc5e29586058a",
    "kk-ky.tzf" to "10a4794ec58ad81a25be9e41e15c06f7a0e8fb567091730cdf69309a50a094fd",
    "ka-hy.tzf" to "597b4283e5d0656afa6442e6e01d080370b4706e089fc518c429cc75a971d2df",
    "lt-lv.tzf" to "6b9cd898258b9e7eef85879e0b41a2af56e91ca6975aa5a570ef3e5f3b388148",
    "yue.tzf" to "a1976fee77ded43003a17bfd6c77645b264c79b3d09543e2bb07d26fa648132c",
    "my.tzf" to "98a6517d220300f8fe9ff2a40b54097a0157149f2efbdf3bc453377b4c65ea09",
    "en-km.tzf" to "5ab914b9d8e694ebfbb97483e732b0988ba2921baf4d36ce65f75182ca8d92d1",
    "ku.tzf" to "0c0a05fb7876b20ebe3abbe58ccddf56f2294561bd75ee175e4a8939f26d20ca",
    "tt-ba.tzf" to "ec7282b816c9a8f2086b3ca97ee88a585f14b576c27fed3679b79039700b326c",
    "mn.tzf" to "499b413f1e53cedb90c535c62ed024622130e67bfe0762fcf4b8a075b583d32d",
    "tg.tzf" to "1b08f1e609a6d5f92e7f1e38ef9177318736edba49846278df07078a0ae0fd21",
    "tk.tzf" to "949368e54cf9627e7efb169359b4efbc371a05f72db30a0065d5cb939d579fac",
    "am.tzf" to "a055c0c0e7b50a5ee20f1a7185f8da096138e3f6f863abac93cb2eae8f4b59e6",
    "be.tzf" to "9a7deed4e0a6d5e9a6c700b4f50a450fccd0866c13aebea8cd6600aca3491e40"
  )

  fun sha256(fileName: String): String? = SHA256[fileName]

  /** [downloaded]: checksum of the file on the phone, or null when it came from 1.4.3 or earlier. */
  fun isOutdated(fileName: String, downloaded: String?): Boolean {
    val latest = SHA256[fileName] ?: return false
    return if (downloaded == null) fileName in CHANGED else downloaded != latest
  }
}
