"""The languages to measure. To try a new one, add it here: the same model files as in CallLanguages.kt, and test speech."""

HF = "https://huggingface.co/{}/resolve/{}/{}"
FILES = ("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt")

MODELS = {
    "parakeet-tdt-110m-en": dict(
        type="NEMO_TRANSDUCER",
        base=HF.format("punitd/sherpa-onnx-nemo-parakeet_tdt_transducer_110m-en-36000-int8", "66a4fa70643dc7ce25c9b38b2f87e1b35ddad33d", ""),
        # The same as Evidence in CallLanguages.kt. weights.py finds them.
        evidence=dict(rate=.18, common=3.17, bias=-5.76),
        script="a-z",
        common=(
            "the be to of and a in that have i it for not on with he as you do at this but his by from they we say her she or an will "
            "my one all would there their what so up out if about who get which go me when make can like time no just him know take into "
            "your good some could them see other than then now only come its over think also back after use two how our work first well "
            "way even want because any these give day most us is are was were been has had did does am im dont thats youre yeah yes okay "
            "ok oh um uh right really very here where why more got going gonna"),
    ),
    "zipformer2-66m-streaming-he": dict(
        type="ZIPFORMER2_STREAMING",
        base=HF.format("ivrit-ai/zipformer2-66m-streaming-he", "ee769a2a13b887f91572eec349458bfb0fe79e7a", "sherpa-onnx/"),
        evidence=dict(sure=2.12, foreign=-3.54, rate=.15),
        script="א-ת",
        common="",
    ),
}

# fleurs: the folder of the language in google/fleurs (CC-BY-4.0), which has read speech in 102 languages.
# spontaneous: a function in prepare.py that finds conversation, if there is any with a licence that allows this.
# numbers: words that count as equal to digits, because models differ in how they write numbers.
# fillers: sounds that a transcript may leave out.
LANGUAGES = {
    "en": dict(
        model="parakeet-tdt-110m-en", fleurs="en_us", spontaneous="ami",
        numbers="zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen "
                "nineteen twenty thirty forty fifty sixty seventy eighty ninety hundred thousand million billion",
        fillers="um uh mm hmm mmhmm uhhuh huh erm mhm",
    ),
    "he": dict(
        model="zipformer2-66m-streaming-he", fleurs="he_il", spontaneous="knesset",
        numbers="אפס אחד אחת שתיים שניים שני שתי שלוש שלושה שלושת ארבע ארבעה חמש חמישה חמשת שש שישה שבע שבעה שמונה תשע תשעה עשר עשרה עשרים "
                "שלושים ארבעים חמישים שישים שבעים שמונים תשעים מאה מאתיים מאות אלף אלפיים אלפים מיליון מיליארד",
        number_prefixes="והבלמשכ",
        fillers="אה אהה אמ אממ",
    ),
}
