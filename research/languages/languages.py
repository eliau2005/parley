"""The languages to measure. To try a new one, add it here: the same model files as in CallLanguages.kt, and test speech."""

HF = "https://huggingface.co/{}/resolve/{}/{}"
FILES = ("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt")

# About 150 of the most common words of a language, in lower case and without punctuation.
ENGLISH = (
    "the be to of and a in that have i it for not on with he as you do at this but his by from they we say her she or an will "
    "my one all would there their what so up out if about who get which go me when make can like time no just him know take into "
    "your good some could them see other than then now only come its over think also back after use two how our work first well "
    "way even want because any these give day most us is are was were been has had did does am im dont thats youre yeah yes okay "
    "ok oh um uh right really very here where why more got going gonna")
# Without those that are English words too, such as "was" and "in".
GERMAN = (
    "ich sie das ist du nicht die und es der wir zu er ein ja mir mit wie den mich auf dass aber eine haben hier war wenn für "
    "ihr sind von dich dir noch da nein nur einen uns kann dem auch als hab schon ihn habe um doch aus mal jetzt wo sein muss "
    "einem nach oder mehr wird bei wer alles nichts werden sehr warum immer etwas dann im wollen können einer denn vor weil "
    "machen gibt okay zum weiß wieder diese soll dein mein würde ihnen über zeit meine heute keine danke wirklich morgen genau "
    "vielleicht des sich hatte wurde durch unter bis kein ganz viel dieser deine damit hallo tschüss bitte müssen halt "
    "eigentlich eben natürlich zur vom sagen gesagt gemacht waren wäre möchte machst hast bist gehen geht kommt ihre ihrer "
    "seine seiner eines beim wurden konnte viele andere anderen jahre jahr zwischen während dieses einige könnte sondern")

MODELS = {
    "parakeet-tdt-110m-en": dict(
        type="NEMO_TRANSDUCER",
        base=HF.format("punitd/sherpa-onnx-nemo-parakeet_tdt_transducer_110m-en-36000-int8", "66a4fa70643dc7ce25c9b38b2f87e1b35ddad33d", ""),
        # The same as Evidence in CallLanguages.kt. weights.py finds them.
        evidence=dict(rate=.18, common=3.17, bias=-5.76),
        script="a-z",
        common=ENGLISH,
    ),
    "zipformer2-66m-streaming-he": dict(
        type="ZIPFORMER2_STREAMING",
        base=HF.format("ivrit-ai/zipformer2-66m-streaming-he", "ee769a2a13b887f91572eec349458bfb0fe79e7a", "sherpa-onnx/"),
        evidence=dict(sure=2.12, foreign=-3.54, rate=.15),
        script="א-ת",
        common="",
    ),
    "parakeet-tdt-0.6b-ultra": dict(
        type="NEMO_TRANSDUCER",
        base=HF.format("csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-ultra-int8", "4b0343cafa24552cee726dedd0c36d7aaf97d87d", ""),
        # Languages it is not the model of, but writes as well as their own model does. Next to it, that one is not used.
        also_hears=["en"],
        evidence=dict(foreign=-2.46, rate=.14, common=7.75, bias=-5.64),
        script="a-zäöüß",
        common=ENGLISH + " " + GERMAN,
    ),
}

# fleurs: the folder of the language in google/fleurs (CC-BY-4.0), which has read speech in 102 languages.
# spontaneous: a function in prepare.py that finds conversation, if there is any with a licence that allows this.
# numbers: words that count as equal to digits, because models differ in how they write numbers.
# fillers: sounds that a transcript may leave out.

# German writes a number as one word (zweiundzwanzig, neunzehnhundert), and "ein" alone is an article, so this is a pattern.
GERMAN_NUMBER = (
    "(?:null|eins|zwei|zwo|drei|vier|fünf|sechs|sieben|acht|neun|zehn|elf|zwölf|sech(?=zehn|zig)|sieb(?=zehn|zig)|zwanzig|dreißig|zig(?<=[a-zß]zig)|"
    "hundert|tausend|ein(?=und|hundert|tausend)|und(?=[a-zäöüß]))+(?:s?te[rnsm]?)?")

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
    "de": dict(
        model="parakeet-tdt-0.6b-ultra", fleurs="de_de", spontaneous="voxpopuli_de",
        numbers=GERMAN_NUMBER + " million millionen milliarde milliarden",
        fillers="äh ähm öh öhm hm mhm mh",
    ),
}


def models_for(codes):
    """The models that hear these languages together: the same as CallLanguages.models."""
    own = [LANGUAGES[code]["model"] for code in codes]
    return list(dict.fromkeys(next((m for m in own if code in MODELS[m].get("also_hears", [])), mine) for code, mine in zip(codes, own)))


def model_of(code, codes):
    """The one of them that hears this language."""
    return next((m for m in models_for(codes) if code in MODELS[m].get("also_hears", [])), LANGUAGES[code]["model"])
