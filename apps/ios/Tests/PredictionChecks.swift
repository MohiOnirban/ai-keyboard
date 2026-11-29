import Foundation

@main struct Check {
  static func main() throws {
    let text = try String(contentsOfFile: "shared/predict.tsv", encoding: .utf8)
    let frequencies = try String(contentsOfFile: "shared/wordfreq.tsv", encoding: .utf8)
    let predictor = Predictor(text, frequencies: frequencies)
    func words(_ word: String, after: String = "", language: TypingLanguage = .english,
      local: [String] = [], history: [String: TypingHistory.Counts] = [:]
    ) -> [String] {
      predictor.suggestions(for: word, after: after, language: language, personal: local, history: history)
    }
    func correction(_ word: String, after: String = "", language: TypingLanguage = .english,
      local: [String] = [], history: [String: TypingHistory.Counts] = [:]
    ) -> String? {
      predictor.correction(for: word, after: after, language: language, personal: local, history: history)
    }

    let repeatedPattern = Predictor("en\twe can improve the draft\nen\twe can improve this project",
      frequencies: "en\timprove\t7114\nen\timprovise\t1680")
    let checks = [
      ("contraction first", words("im").first == "I'm"),
      ("original preserved", words("im").contains("im")),
      ("transposition", words("teh").first == "the"),
      ("missing letter", words("helo").contains("hello")),
      ("extra letter", words("mesage", after: "we can").contains("message")),
      ("adjacent substitution", words("trqin", after: "take the").contains("train")),
      ("missing space", words("liketo", after: "would you").contains("like to")),
      ("partial completion", words("becau", after: "I know").contains("because")),
      ("context", words("", after: "how are").first == "you"),
      ("multi-word context", words("", after: "am going").first == "to"),
      ("Banglish completion", words("am", language: .banglish).contains("amar")),
      ("Bangla completion", words("কেম", language: .bangla).first == "কেমন"),
      ("Banglish context", words("", after: "ami tomake", language: .banglish).first == "bhalobashi"),
      ("personal first", words("zan", local: ["Zanovia"]).first == "Zanovia"),
      ("personal language isolation", words("zan", language: .bangla, local: ["Zanovia"]).isEmpty),
      ("sentence context reset", Predictor.previous(in: "I can. ") == ""),
      ("Bangla context", Predictor.context(in: "আমি একটু ") == "আমি একটু"),
      ("high-confidence automatic edit", correction("teh") == "the"),
      ("automatic contraction at sentence start", correction("im") == "I'm"),
      ("uncontextual contraction I'm", correction("im", after: "well") == "I'm"),
      ("uncontextual contraction you're", correction("youre", after: "perhaps") == "you're"),
      ("unambiguous letter swaps", correction("becuase", after: "it happened") == "because"),
      ("repeated letters", correction("tommorow", after: "see you") == "tomorrow"),
      ("vowel swap", correction("definately", after: "this is") == "definitely"),
      ("ambiguous id", correction("id", after: "well") == nil),
      ("uppercase initialism", correction("IM", after: "well") == nil),
      ("saved contraction form", correction("im", after: "well", local: ["im"]) == nil),
      ("one collocation cannot settle competing spellings", correction("improvse", after: "we can") == nil &&
        words("improvse", after: "we can").contains("improvise")),
      ("repeated collocation can settle competing spellings", repeatedPattern.correction(for: "improvse",
        after: "we can", language: .english, personal: []) == "improve"),
      ("intentional spelling", correction("teh", local: ["Teh"]) == nil),
      ("capitalized name", correction("Teh") == nil),
      ("valid ambiguous word", correction("cant", after: "the ancient") == nil),
      ("Banglish protection", correction("koros", language: .banglish) == nil),
      ("mixed typing protection", correction("koros") == nil),
      ("uppercase name preserved", correction("Imran", after: "please") == nil &&
        words("Imran", after: "please").contains("Imran")),
      ("lowercase name preserved", correction("imran", after: "please") == nil &&
        words("imran", after: "please").contains("imran")),
      ("other names preserved", ["Nusrat", "Nayem"].allSatisfy {
        correction($0, after: "please") == nil && words($0, after: "please").contains($0)
      }),
      ("sentence-start name preserved", predictor.correction(for: "Imran", after: "", language: .english,
        personal: [], allowInitialCapital: true) == nil),
      ("attested joined words", correction("howareyou") == "how are you"),
      ("address protection", correction("hi@example.com") == nil),
    ]
    for (name, success) in checks { precondition(success, name) }

    precondition(correction("yuu", after: "are") == "you")
    precondition(Array(words("yuu", after: "are").prefix(2)) == ["you", "yuu"])
    precondition(correction("yuu", after: "quartz") == nil)
    precondition(correction("you", after: "are") == nil)
    precondition(correction("yuu", after: "are", local: ["Yuu"]) == nil)
    precondition(correction("yuu", after: "are", language: .banglish) == nil)
    var literalHistory = TypingHistory()
    literalHistory.record("yuu", in: .english, as: .accepted)
    precondition(correction("yuu", after: "are", history: literalHistory.words(in: .english)) == nil)
    var undoHistory = TypingHistory()
    undoHistory.reject("yuu", suggestion: "you", in: .english)
    precondition(correction("yuu", after: "are", history: undoHistory.words(in: .english)) == nil)
    let shortWords = Predictor("en\tat sea today\nen\tat sea again\nen\ton sea ice", frequencies: "en\tsea\t200000")
    precondition(shortWords.correction(for: "saa", after: "at", language: .english, personal: []) == "sea")
    precondition(shortWords.correction(for: "saa", after: "on", language: .english, personal: []) == nil)

    let recoveryCases = [
      ("boyfirn", "boyfriend"), ("freindhsip", "friendship"), ("qeuston", "question"),
      ("bthday", "birthday"), ("acomodaton", "accommodation"),
    ]
    for (typed, expected) in recoveryCases {
      let suggestions = words(typed)
      precondition(suggestions.contains(typed) && suggestions.contains(expected), "\(typed): \(suggestions)")
      precondition(correction(typed) == nil)
    }
    precondition(words("boyfirn", local: ["Boyfirn"]) == ["boyfirn"])
    var recoveryHistory = TypingHistory()
    recoveryHistory.record("boyfirn", in: .english, as: .typed)
    recoveryHistory.record("boyfirn", in: .english, as: .accepted)
    precondition(words("boyfirn", history: recoveryHistory.words(in: .english)) == ["boyfirn"])
    recoveryHistory = TypingHistory()
    recoveryHistory.reject("boyfirn", suggestion: "boyfriend", in: .english)
    precondition(!words("boyfirn", history: recoveryHistory.words(in: .english)).contains("boyfriend"))
    precondition(correction("Boyfirn") == nil)

    let ranker = Predictor("en\tgold medal\nen\tgood weather\nen\twe will be there", frequencies:
      "en\tgood\t80000\nen\tgold\t12000\nen\tdefinitely\t20000\nen\tback\t500000\nen\tend\t180000\nen\tbacked\t12000")
    func offer(following: String = "", hints: [Int: Character] = [:]) -> String? {
      ranker.suggestions(for: "gopd", after: "", language: .english, personal: [], following: following,
        touchHints: hints).first { $0 != "gopd" }
    }
    precondition(offer() == "good")
    precondition(offer(following: "medal") == "gold")
    precondition(offer(hints: [2: "l"]) == "gold")
    precondition(ranker.correction(for: "wewillbethere", after: "", language: .english, personal: []) == "we will be there")
    precondition(ranker.correction(for: "wewillbethere", after: "", language: .english, personal: [], allowSegmentation: false) == nil)
    precondition(ranker.correction(for: "definatly", after: "", language: .english, personal: []) == "definitely")
    precondition(ranker.correction(for: "backend", after: "", language: .english, personal: []) == nil)
    precondition(ranker.glideVocabulary(language: .english)["weather"] != nil)
    var rejected = TypingHistory()
    rejected.reject("definatly", suggestion: "definitely", in: .english)
    precondition(ranker.correction(for: "definatly", after: "", language: .english, personal: [],
      history: rejected.words(in: .english)) == nil)
    precondition(ranker.correction(for: "definitley", after: "", language: .english, personal: [],
      history: rejected.words(in: .english)) == "definitely")

    var pairs = TypingHistory()
    pairs.record("today", in: .english, as: .accepted, after: "good")
    precondition(pairs.following("good", in: .banglish).isEmpty)
    let restoredPairs = try JSONDecoder().decode(TypingHistory.self, from: JSONEncoder().encode(pairs))
    precondition(ranker.suggestions(for: "", after: "good", language: .english, personal: [],
      learnedNext: restoredPairs.following("good", in: .english)).first == "today")

    var history = TypingHistory()
    history.record("zano", in: .english, as: .typed)
    history.record("zano", in: .english, as: .accepted)
    history.record("the", in: .english, as: .rejected)
    history.record("a1@b.com", in: .english, as: .typed)
    history.record("ভালো", in: .english, as: .typed)
    let local = history.words(in: .english)
    precondition(words("zan", history: local).contains("zano"))
    precondition(correction("teh", history: local) == nil)
    precondition(local.count == 2)
    let json = try JSONEncoder().encode(history)
    let restored = try JSONDecoder().decode(TypingHistory.self, from: json)
    precondition(restored == history)
    print("Predictor and local history checks passed")
  }
}
