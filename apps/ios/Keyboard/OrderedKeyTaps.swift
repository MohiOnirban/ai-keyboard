import CoreGraphics
import Foundation

// A finger can slip beyond the slot it contacted before lifting. Keep the
// original slot within that small margin, and cancel a drag that exits it.
struct LetterReleaseRegion {
  private let origin: CGPoint
  private let glideDistance: CGFloat
  private let bounds: CGRect
  private let rolloverBounds: CGRect?
  private let quickRollBounds: CGRect?
  private var exited = false
  private var exitedRollover = false
  private var exitedQuickRoll = false

  init(slot: CGRect, touchDown: CGPoint, leftLetter: Bool = true, rightLetter: Bool = true) {
    origin = touchDown
    glideDistance = slot.width * 0.82
    bounds = slot.insetBy(dx: -slot.width * 0.30, dy: -slot.height * 0.30)
    let innerSlot = slot.insetBy(dx: slot.width * 0.12, dy: slot.height * 0.12)
    // A short overlapping press with a clear origin can finish at the next
    // key center on the same row. Taps starting at the boundary use the usual area.
    rolloverBounds = innerSlot.contains(touchDown)
      ? slot.insetBy(dx: -slot.width * 0.58, dy: -slot.height * 0.30) : nil
    // A thumb can roll as far as the next letter before its partner lands.
    // Measure from the landing point; a left-of-center O can finish beyond I's center.
    let left = leftLetter ? touchDown.x - 1.10 * slot.width : slot.minX
    let right = rightLetter ? touchDown.x + 1.10 * slot.width : slot.maxX
    quickRollBounds = innerSlot.contains(touchDown)
      ? CGRect(x: left, y: slot.minY, width: right - left, height: slot.height) : nil
  }

  mutating func record(_ point: CGPoint) {
    if !bounds.contains(point) { exited = true }
    if rolloverBounds?.contains(point) != true { exitedRollover = true }
    if quickRollBounds?.contains(point) != true { exitedQuickRoll = true }
  }

  func accepts(after elapsed: TimeInterval, overlapping: Bool = false) -> Bool {
    !exited || (elapsed <= 0.20 && !exitedQuickRoll)
      || (overlapping && elapsed < 0.40 && !exitedRollover)
  }

  func startsGlide(at point: CGPoint, after elapsed: TimeInterval) -> Bool {
    !accepts(after: elapsed) && hypot(point.x - origin.x, point.y - origin.y) >= glideDistance
  }
}

// Completed presses wait behind earlier fingers that are still down. Actions
// run at release and use the document state left by the preceding action.
final class OrderedKeyTaps {
  final class Token {
    fileprivate(set) var overlapped = false
  }

  private struct Entry {
    let token: Token
    let timestamp: Double
    var ended = false
    var action: (() -> Void)?
  }

  private var entries: [Entry] = []

  func begin(at timestamp: Double) -> Token {
    let token = Token()
    for entry in entries where !entry.ended {
      entry.token.overlapped = true
      token.overlapped = true
    }
    let entry = Entry(token: token, timestamp: timestamp)
    if let later = entries.firstIndex(where: { $0.timestamp > timestamp }) {
      entries.insert(entry, at: later)
    } else {
      entries.append(entry)
    }
    return token
  }

  func finish(_ token: Token, action: (() -> Void)? = nil) {
    guard let index = entries.firstIndex(where: { $0.token === token }) else { return }
    entries[index].ended = true
    entries[index].action = action
    commitReleased()
  }

  // A deliberate layout switch retires any contacts still on the old deck.
  // A released key already completed on that deck keeps its action.
  func finishBeforeLayoutChange() {
    entries.removeAll { !$0.ended }
    commitReleased()
  }

  private func commitReleased() {
    while let first = entries.first, first.ended {
      entries.removeFirst()
      first.action?()
    }
  }

  func reset() {
    entries.removeAll()
  }
}
