import AppKit
import SwiftUI

enum ScreenCleaningTone: String, CaseIterable, Identifiable, Equatable {
    case black
    case white
    case blue

    var id: String { rawValue }

    var title: String {
        switch self {
        case .black: String(localized: "Black")
        case .white: String(localized: "White")
        case .blue: String(localized: "Blue")
        }
    }

    var color: Color {
        switch self {
        case .black: .black
        case .white: .white
        case .blue: Color(red: 0.03, green: 0.11, blue: 0.24)
        }
    }

    var nsColor: NSColor {
        switch self {
        case .black: .black
        case .white: .white
        case .blue: NSColor(red: 0.03, green: 0.11, blue: 0.24, alpha: 1)
        }
    }
}

struct ScreenCleaningView: View {
    @State private var tone = ScreenCleaningTone.black

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.sectionGap) {
            Label(String(localized: "Screen Cleaning"), systemImage: "sparkles.rectangle")
                .font(.title2.weight(.semibold))
            Text(String(localized: "Cover every connected display with a clean surface while you wipe it."))
                .foregroundStyle(.secondary)
            Picker(String(localized: "Surface"), selection: $tone) {
                ForEach(ScreenCleaningTone.allCases) { option in
                    Text(option.title).tag(option)
                }
            }
            .pickerStyle(.segmented)
            Button {
                ScreenCleaningController.shared.start(tone: tone)
            } label: {
                Label(String(localized: "Start Screen Cleaning"), systemImage: "play.fill")
            }
            .buttonStyle(.borderedProminent)
            Text(String(localized: "Press Escape or select Exit on any display to finish."))
                .font(.caption)
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: 520, alignment: .leading)
        .padding(Spacing.screenEdge)
    }
}

@MainActor
final class ScreenCleaningController {
    static let shared = ScreenCleaningController()
    private var windows: [NSWindow] = []

    func start(tone: ScreenCleaningTone) {
        stop()
        for screen in NSScreen.screens {
            let window = NSWindow(
                contentRect: screen.frame,
                styleMask: [.borderless],
                backing: .buffered,
                defer: false,
                screen: screen
            )
            window.level = .screenSaver
            window.isOpaque = true
            window.backgroundColor = tone.nsColor
            window.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .stationary]
            let keyView = ScreenCleaningKeyView(frame: .zero) { [weak self] in
                self?.stop()
            }
            let hosting = NSHostingView(rootView: ScreenCleaningOverlay(tone: tone) { [weak self] in
                self?.stop()
            })
            keyView.addSubview(hosting)
            hosting.translatesAutoresizingMaskIntoConstraints = false
            NSLayoutConstraint.activate([
                hosting.leadingAnchor.constraint(equalTo: keyView.leadingAnchor),
                hosting.trailingAnchor.constraint(equalTo: keyView.trailingAnchor),
                hosting.topAnchor.constraint(equalTo: keyView.topAnchor),
                hosting.bottomAnchor.constraint(equalTo: keyView.bottomAnchor)
            ])
            window.contentView = keyView
            window.makeKeyAndOrderFront(nil)
            keyView.window?.makeFirstResponder(keyView)
            windows.append(window)
        }
    }

    func stop() {
        windows.forEach { $0.orderOut(nil) }
        windows.removeAll()
        NSApp.activate(ignoringOtherApps: true)
    }
}

private final class ScreenCleaningKeyView: NSView {
    private let onExit: () -> Void

    init(frame frameRect: NSRect, onExit: @escaping () -> Void) {
        self.onExit = onExit
        super.init(frame: frameRect)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { nil }

    override var acceptsFirstResponder: Bool { true }

    override func keyDown(with event: NSEvent) {
        if event.keyCode == 53 {
            onExit()
        } else {
            super.keyDown(with: event)
        }
    }
}

private struct ScreenCleaningOverlay: View {
    let tone: ScreenCleaningTone
    let onExit: () -> Void

    var body: some View {
        VStack(spacing: Spacing.elementNormal) {
            Image(systemName: "sparkles.rectangle")
                .font(.system(size: 36))
            Text(String(localized: "Screen Cleaning"))
                .font(.title2.weight(.semibold))
            Button(String(localized: "Exit"), action: onExit)
                .buttonStyle(.borderedProminent)
        }
        .foregroundStyle(tone == .white ? .black : .white)
        .padding(Spacing.sectionGap)
        .background(.black.opacity(tone == .white ? 0.08 : 0.3), in: RoundedRectangle(cornerRadius: Radius.card))
    }
}
