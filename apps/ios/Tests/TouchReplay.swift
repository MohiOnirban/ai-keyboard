import Foundation

@main
struct TouchReplay {
  static func main() throws {
    let language = TouchLanguage(try String(contentsOfFile: CommandLine.arguments[1], encoding: .utf8))
    let input = try String(contentsOfFile: CommandLine.arguments[2], encoding: .utf8)
    var layouts: [String: [TouchCell]] = [:]
    var profiles: [String: TouchCalibration] = [:]
    let typedContext = CommandLine.arguments.dropFirst(3).first == "--typed-context"
    var contextualWord = "", personalizedWord = ""
    var elapsed: [UInt64] = []
    for line in input.split(whereSeparator: \.isNewline) {
      let fields = line.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
      if fields[0] == "key" {
        layouts[fields[1], default: []].append(TouchCell(label: fields[2],
          x: Double(fields[3])!, y: Double(fields[4])!, width: Double(fields[5])!, height: Double(fields[6])!))
        continue
      }
      guard fields[0] == "train" || fields[0] == "test" else { continue }
      let layout = fields[1], group = fields[2], intended = fields[5]
      let x = Double(fields[6])!, y = Double(fields[7])!
      let cells = layouts[layout, default: []]
      let baseline = cells.first { abs(x - $0.x) < $0.width / 2 && abs(y - $0.y) < $0.height / 2 }
      let profile = profiles[layout, default: TouchCalibration()]
      let wordStart = fields[4] == "-"
      if wordStart {
        contextualWord = ""
        personalizedWord = ""
      }
      let reference = wordStart ? "" : fields[4]
      let start = DispatchTime.now().uptimeNanoseconds
      let strengths = language.strengths(language: fields[3], prefix: typedContext ? personalizedWord : reference)
      let personal = baseline.flatMap { _ in TouchResolver.choose(cells, x: x, y: y, strengths: strengths, calibration: profile) }
      elapsed.append(DispatchTime.now().uptimeNanoseconds - start)
      if fields[0] == "train" {
        if let personal, personal.label == baseline?.label {
          profiles[layout, default: TouchCalibration()].observe(personal, x: x, y: y)
        }
        continue
      }
      let geometry = baseline.flatMap { _ in TouchResolver.choose(cells, x: x, y: y) }
      let contextualPrior = typedContext ? language.strengths(language: fields[3], prefix: contextualWord) : strengths
      let context = baseline.flatMap { _ in TouchResolver.choose(cells, x: x, y: y, strengths: contextualPrior) }
      if typedContext {
        contextualWord += context?.label ?? ""
        personalizedWord += personal?.label ?? ""
      }
      print([group, intended, baseline?.label ?? "-", geometry?.label ?? "-", context?.label ?? "-",
        personal?.label ?? "-"].joined(separator: "\t"))
    }
    if !elapsed.isEmpty {
      elapsed.sort()
      let profileBytes = try JSONEncoder().encode(profiles).count
      let stats = "p50_ns=\(elapsed[elapsed.count / 2]) p95_ns=\(elapsed[elapsed.count * 95 / 100]) "
        + "p99_ns=\(elapsed[elapsed.count * 99 / 100]) profile_bytes=\(profileBytes)\n"
      FileHandle.standardError.write(Data(stats.utf8))
    }
  }
}
