import UIKit

/// A visual overlay. UIKit continues delivering the original contact to its period key.
final class QuickPunctuation {
  static let holdDuration: TimeInterval = 0.275
  static let rows = [
    ["&", "%", "+", "\"", "-", ":", "'", "@"],
    [";", "/", "(", ")", "#", "!", ",", "?"],
  ]
  static let spokenNames = [
    "Ampersand", "Percent", "Plus", "Double quote", "Hyphen", "Colon", "Apostrophe", "At sign",
    "Semicolon", "Slash", "Left parenthesis", "Right parenthesis", "Number sign", "Exclamation mark", "Comma", "Question mark",
  ]

  private weak var host: UIView?
  private weak var key: DeckKey?
  private var owner: ObjectIdentifier?
  private var pending: DispatchWorkItem?
  private var overlay: PunctuationOverlay?

  init(key: DeckKey, host: UIView) {
    self.key = key
    self.host = host
  }

  func begin(_ touch: UITouch, token: OrderedKeyTaps.Token) {
    guard owner == nil, let host else { return }
    let origin = touch.location(in: host)
    let id = ObjectIdentifier(touch)
    owner = id
    let hold = DispatchWorkItem { [weak self] in
      guard let self, let host = self.host, let key = self.key, key.window != nil,
        !token.overlapped, self.owner == id else { return }
      key.hidePreview()
      let popup = PunctuationOverlay(host: host, anchor: key.convert(key.bounds, to: host), origin: origin)
      self.overlay = popup
      host.addSubview(popup)
      popup.reveal()
    }
    pending = hold
    DispatchQueue.main.asyncAfter(deadline: .now() + Self.holdDuration, execute: hold)
  }

  func move(_ touch: UITouch, from start: CGPoint) {
    guard owner == ObjectIdentifier(touch), let key else { return }
    if let overlay {
      overlay.select(at: touch.location(in: overlay))
    } else {
      let p = touch.location(in: key)
      if hypot(p.x - start.x, p.y - start.y) > 10 { pending?.cancel() }
    }
  }

  enum Release { case tap, selected(String), cancelled }

  func end(_ touch: UITouch, after elapsed: TimeInterval) -> Release {
    guard owner == ObjectIdentifier(touch) else { return .tap }
    defer { cancel() }
    // Event timestamps remain accurate if the main queue delivered a queued lift after the timer.
    guard elapsed >= Self.holdDuration, let overlay else { return .tap }
    overlay.select(at: touch.location(in: overlay))
    return overlay.selection.map(Release.selected) ?? .cancelled
  }

  func cancel() {
    pending?.cancel()
    pending = nil
    owner = nil
    overlay?.removeFromSuperview()
    overlay = nil
  }
}

private final class PunctuationOverlay: UIView {
  private let panel = UIView(), highlight = UIView()
  private let anchor: CGRect, origin: CGPoint, cells: CGRect, side: CGFloat
  private var index: Int?
  var selection: String? { index.map { QuickPunctuation.rows[$0 / 8][$0 % 8] } }

  init(host: UIView, anchor: CGRect, origin: CGPoint) {
    self.anchor = anchor
    self.origin = origin
    let safe = host.safeAreaLayoutGuide.layoutFrame.insetBy(dx: 4, dy: 0)
    // Reference: eight evenly pitched columns with 0.3 cell of padding on each side.
    let cell = max(1, min(55, safe.width / 8.6, host.bounds.width / 10.55,
      (anchor.minY - safe.minY - 2) / 2.6))
    side = cell
    let pad = 0.30 * cell
    let size = CGSize(width: 8 * cell + 2 * pad, height: 2 * cell + 2 * pad)
    let x = min(max(safe.minX, anchor.midX - pad - 6.5 * cell), safe.maxX - size.width)
    let y = max(safe.minY, anchor.minY - 2 - size.height)
    cells = CGRect(x: x + pad, y: y + pad, width: 8 * cell, height: 2 * cell)
    super.init(frame: host.bounds)
    isUserInteractionEnabled = false
    isAccessibilityElement = true
    accessibilityIdentifier = "quick-punctuation-menu"
    accessibilityLabel = "Quick punctuation"
    backgroundColor = Deck.background.withAlphaComponent(0.56)
    panel.frame = CGRect(origin: CGPoint(x: x, y: y), size: size)
    panel.backgroundColor = Deck.color(0xD9DFDB, 0x36413D)
    panel.layer.cornerRadius = 0.78 * cell
    panel.layer.cornerCurve = .continuous
    addSubview(panel)
    highlight.backgroundColor = Deck.color(0x82CBC1, 0x347A68)
    highlight.layer.cornerRadius = cell * 0.5
    panel.addSubview(highlight)
    for (i, symbol) in QuickPunctuation.rows.joined().enumerated() {
      let label = UILabel(frame: CGRect(x: pad + CGFloat(i % 8) * cell,
        y: pad + CGFloat(i / 8) * cell, width: cell, height: cell))
      label.text = symbol
      label.textColor = Deck.ink
      label.textAlignment = .center
      label.font = .systemFont(ofSize: cell * 0.54, weight: .regular)
      panel.addSubview(label)
    }
    mark(14)
  }

  required init?(coder: NSCoder) { fatalError() }

  func reveal() {
    guard !UIAccessibility.isReduceMotionEnabled else { return }
    alpha = 0
    panel.transform = CGAffineTransform(translationX: 0, y: 3)
    UIView.animate(withDuration: 0.11, delay: 0, options: [.curveEaseOut, .allowUserInteraction]) {
      self.alpha = 1
      self.panel.transform = .identity
    }
  }

  func select(at point: CGPoint) {
    // A thumb may travel sideways along Space or Return without ever entering the panel.
    // Project that approach onto the nearest bottom-row column until the end of the key row.
    let bottomLane = CGRect(x: panel.frame.minX, y: panel.frame.maxY,
      width: panel.frame.width, height: max(0, anchor.maxY - panel.frame.maxY))
    if anchor.contains(point), hypot(point.x - origin.x, point.y - origin.y) <= 4 {
      mark(14)
    } else if panel.frame.contains(point) || bottomLane.contains(point) {
      let column = min(7, max(0, Int(floor((point.x - cells.minX) / side))))
      let row = min(1, max(0, Int(floor((point.y - cells.minY) / side))))
      mark(row * 8 + column)
    } else {
      mark(nil)
    }
  }

  private func mark(_ next: Int?) {
    guard next != index else { return }
    let previous = index
    index = next
    accessibilityValue = selection
    highlight.isHidden = next == nil
    guard let next else { return }
    let pad = cells.minX - panel.frame.minX
    let target = CGRect(x: pad + CGFloat(next % 8) * side, y: pad + CGFloat(next / 8) * side,
      width: side, height: side)
    if previous != nil, !UIAccessibility.isReduceMotionEnabled {
      UIView.animate(withDuration: 0.055, delay: 0,
        options: [.curveEaseOut, .beginFromCurrentState, .allowUserInteraction]) { self.highlight.frame = target }
    } else {
      highlight.frame = target
    }
  }
}
