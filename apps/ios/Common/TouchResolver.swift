import Foundation

struct TouchCell: Equatable {
  let label: String
  let x: Double
  let y: Double
  let width: Double
  let height: Double

  func offset(x: Double, y: Double) -> (x: Double, y: Double) {
    ((x - self.x) / width, (y - self.y) / height)
  }
}

struct TouchLanguage {
  private var contexts: [String: [String: [String: Int]]] = [:]

  init(_ table: String) {
    for row in table.split(whereSeparator: \.isNewline) {
      let fields = row.unicodeScalars.split(separator: "\t", maxSplits: 2)
      guard fields.count == 3 else { continue }
      var strengths: [String: Int] = [:]
      for field in fields[2].split(separator: ",") {
        let pair = field.split(separator: "=", maxSplits: 1)
        if pair.count == 2, pair[0].count == 1, let value = Int(String(pair[1])), (1...100).contains(value) {
          strengths[String(pair[0])] = value
        }
      }
      contexts[String(fields[0]), default: [:]][String(fields[1])] = strengths
    }
  }

  func strengths(language: String, prefix: String, startsWord: Bool = true) -> [String: Int] {
    guard !prefix.isEmpty, let table = contexts[language] else { return [:] }
    if startsWord, prefix.unicodeScalars.dropFirst(6).isEmpty, let initial = table["^" + prefix.lowercased()] {
      return initial
    }
    let suffix = String(prefix.unicodeScalars.suffix(2)).lowercased().unicodeScalars
    return table[String(suffix)] ?? table[String(suffix.suffix(1))] ?? [:]
  }
}

struct TouchCalibration: Codable {
  private struct Mean: Codable {
    var x = 0.0
    var y = 0.0
    var count = 0
  }

  private var keys: [String: Mean] = [:]

  func offset(for label: String) -> (x: Double, y: Double) {
    guard let mean = keys[label] else { return (0, 0) }
    let weight = Double(mean.count) / (Double(mean.count) + 8)
    return (min(0.08, max(-0.08, mean.x)) * weight, min(0.08, max(-0.08, mean.y)) * weight)
  }

  @discardableResult
  mutating func observe(_ cell: TouchCell, x: Double, y: Double) -> Bool {
    let offset = cell.offset(x: x, y: y)
    guard abs(offset.x) <= 0.42, abs(offset.y) <= 0.42 else { return false }
    var mean = keys[cell.label, default: Mean()]
    mean.count = min(48, mean.count + 1)
    mean.x += (offset.x - mean.x) / Double(mean.count)
    mean.y += (offset.y - mean.y) / Double(mean.count)
    keys[cell.label] = mean
    return true
  }
}

enum TouchResolver {
  static func choose(_ cells: [TouchCell], x: Double, y: Double, strengths: [String: Int] = [:],
    calibration: TouchCalibration? = nil) -> TouchCell? {
    var best: TouchCell?
    var bestScore = Double.infinity
    for cell in cells {
      guard cell.width > 0, cell.height > 0 else { continue }
      let offset = cell.offset(x: x, y: y)
      if abs(offset.x) <= 0.30, abs(offset.y) <= 0.30 { return cell }
      guard abs(offset.x) <= 0.78, abs(offset.y) <= 0.78 else { continue }
      let shift = calibration?.offset(for: cell.label) ?? (x: 0.0, y: 0.0)
      let dx = offset.x - shift.x, dy = offset.y - shift.y
      let score = dx * dx + dy * dy - 0.30 * Double(strengths[cell.label.lowercased(), default: 0]) / 100
      if score < bestScore {
        best = cell
        bestScore = score
      }
    }
    return best
  }
}
