import SwiftUI
import WidgetKit

private struct QuickActionsEntry: TimelineEntry {
    let date = Date()
}

/// Actions are static. LanguageStore reloads all widgets on a language change.
private struct QuickActionsProvider: TimelineProvider {
    func placeholder(in context: Context) -> QuickActionsEntry {
        QuickActionsEntry()
    }

    func getSnapshot(in context: Context, completion: @escaping (QuickActionsEntry) -> Void) {
        completion(QuickActionsEntry())
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<QuickActionsEntry>) -> Void) {
        completion(Timeline(entries: [QuickActionsEntry()], policy: .never))
    }
}

struct QuickActionsWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "QuickActionsWidget", provider: QuickActionsProvider()) { _ in
            QuickActionsView()
                .widgetLanguage()
                .containerBackground(.fill.tertiary, for: .widget)
        }
        .configurationDisplayName("Quick Actions")
        .description("Open Swipe or a cleanup tool.")
        .supportedFamilies([.systemSmall, .systemMedium])
    }
}

private struct QuickActionsView: View {
    @Environment(\.widgetFamily) private var family
    private let swipeIcon = "rectangle.portrait.on.rectangle.portrait.angled"

    var body: some View {
        if family == .systemSmall {
            VStack(spacing: 10) {
                Image(systemName: swipeIcon)
                    .font(.largeTitle)
                    .foregroundStyle(.blue)
                    .widgetAccentable()
                    .accessibilityHidden(true)
                Text("Review with Swipe")
                    .font(.headline)
                    .multilineTextAlignment(.center)
                    .lineLimit(3)
                    .minimumScaleFactor(0.7)
            }
            .widgetURL(WidgetLinks.swipe)
        } else {
            VStack(spacing: 8) {
                HStack(spacing: 8) {
                    action("Swipe", icon: swipeIcon, color: .blue, url: WidgetLinks.swipe)
                    action("Screenshots", icon: "camera.viewfinder", color: .indigo, url: WidgetLinks.screenshots)
                }
                HStack(spacing: 8) {
                    action("Duplicates", icon: "doc.on.doc", color: .orange, url: WidgetLinks.duplicates)
                    action("Large Files", icon: "externaldrive", color: .teal, url: WidgetLinks.largeFiles)
                }
            }
        }
    }

    private func action(_ title: LocalizedStringKey, icon: String, color: Color, url: URL) -> some View {
        Link(destination: url) {
            HStack(spacing: 6) {
                Image(systemName: icon)
                    .foregroundStyle(color)
                    .widgetAccentable()
                    .accessibilityHidden(true)
                Text(title)
                    .font(.caption.bold())
                    .foregroundStyle(.primary)
                    .lineLimit(2)
                    .minimumScaleFactor(0.7)
            }
            .padding(.horizontal, 6)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(color.opacity(0.12), in: RoundedRectangle(cornerRadius: 12))
            .contentShape(Rectangle())
        }
    }
}

#Preview(as: .systemSmall) {
    QuickActionsWidget()
} timeline: {
    QuickActionsEntry()
}

#Preview(as: .systemMedium) {
    QuickActionsWidget()
} timeline: {
    QuickActionsEntry()
}
