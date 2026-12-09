import Foundation
import PackagePlugin

@main
struct LocalizationCatalog: BuildToolPlugin {
    func createBuildCommands(context: PluginContext, target: Target) throws -> [Command] {
        let scripts = context.package.directoryURL.appendingPathComponent("Scripts/localization")
        let categories = scripts.appendingPathComponent("plural-categories.json")
        let languages = try JSONDecoder().decode([String: [String]].self, from: Data(contentsOf: categories)).keys.sorted()
        let translations = scripts.appendingPathComponent("translations")
        let translationFiles = languages.filter { $0 != "en" }.map {
            translations.appendingPathComponent($0 + ".json")
        }.filter { FileManager.default.fileExists(atPath: $0.path) }
        let inputs = translationFiles + [
            categories, scripts.appendingPathComponent("render-catalog.py"),
            scripts.appendingPathComponent("catalog-entries.json"), translations.appendingPathComponent("_plural-keys.json"),
            translations.appendingPathComponent("_scan-findings.json"), translations.appendingPathComponent("_media-cleanup.json"),
            translations.appendingPathComponent("_monitor.json"), translations.appendingPathComponent("_review.json"),
            translations.appendingPathComponent("_release-safety.json")
        ]
        let compiler = scripts.appendingPathComponent("compile-catalog.sh")
        let output = context.pluginWorkDirectoryURL
        let tables = languages.flatMap { language in
            ["Localizable.strings", "Localizable.stringsdict"].map {
                output.appendingPathComponent(language + ".lproj").appendingPathComponent($0)
            }
        }
        return [.buildCommand(
            displayName: "Compile \(target.name) translations",
            executable: URL(fileURLWithPath: "/bin/sh"),
            arguments: [compiler.path, target.name, output.path],
            inputFiles: Array(Set([compiler] + inputs + inputs.map { $0.resolvingSymlinksInPath() })).sorted { $0.path < $1.path },
            outputFiles: tables
        )]
    }
}
