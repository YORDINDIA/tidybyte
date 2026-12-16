import Foundation

enum OrganizeServiceFactory {
    /// One service for the app, so Smart Categories and the Organize tool share
    /// the same registry, journal and write guard.
    static let shared: any OrganizeServicing = OrganizeService.live()

    static func make() -> any OrganizeServicing { shared }
}
