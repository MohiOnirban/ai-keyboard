import Foundation

@main
struct TouchChecks {
  static func main() throws {
    let table = try String(contentsOfFile: CommandLine.arguments[1], encoding: .utf8)
    let language = TouchLanguage(table)
    let bangla = language.strengths(language: "bn", prefix: "আব")
    precondition(bangla["া"] != nil && bangla["্"] != nil, "Parse dependent vowel and virama weights")

    let contexts = TouchLanguage("en\t^t\th=90\nen\tt\to=20")
    precondition(contexts.strengths(language: "en", prefix: "T") == ["h": 90])
    precondition(contexts.strengths(language: "en", prefix: "T", startsWord: false) == ["o": 20])

    let long = TouchLanguage("""
      banglish\t^bhalob\ta=62
      banglish\t^xbhalob\tz=99
      banglish\tob\te=35
      bn\t^অপেক্ষ\tা=94
      bn\t্ষ\tর=12
      """)
    precondition(long.strengths(language: "banglish", prefix: "BHALOB") == ["a": 62])
    for prefix in ["xbhalob", "alob"] {
      precondition(long.strengths(language: "banglish", prefix: prefix) == ["e": 35])
    }
    precondition(long.strengths(language: "banglish", prefix: "bhalob", startsWord: false) == ["e": 35])
    precondition(long.strengths(language: "bn", prefix: "অপেক্ষ") == ["া": 94])
    precondition(long.strengths(language: "bn", prefix: "অপেক্ষ", startsWord: false) == ["র": 12])

    let a = TouchCell(label: "a", x: 0, y: 0, width: 1, height: 1)
    let b = TouchCell(label: "b", x: 1, y: 0, width: 1, height: 1)
    let keys = [a, b]
    precondition(TouchResolver.choose(keys, x: 0.30, y: 0.30, strengths: ["b": 100]) == a)
    precondition(TouchResolver.choose(keys, x: 0.47, y: 0) == a)

    var calibration = TouchCalibration()
    precondition(!calibration.observe(a, x: -0.49, y: 0))
    for _ in 0..<64 { calibration.observe(a, x: -0.35, y: 0) }
    let payload = try JSONEncoder().encode(["portrait": calibration])
    let restored = try JSONDecoder().decode([String: TouchCalibration].self, from: payload)
    precondition(TouchResolver.choose(keys, x: 0.47, y: 0, calibration: restored["portrait"]) == b)
    precondition(TouchResolver.choose(keys, x: 0.47, y: 0, calibration: restored["landscape"]) == a)
    print("iOS touch calibration and language checks passed")
  }
}
