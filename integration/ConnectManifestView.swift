import SwiftUI

/// Host supplies native slots and preference bindings from its existing Connect model.
/// Engine actions have no payload other than the validated identifier.
@MainActor public struct ConnectManifestView: View {
    public let manifest: ConnectManifest
    public let bindingFor: (String) -> Binding<Bool>?
    public let slotFor: (String) -> AnyView?
    public let hostAction: (String) -> Void
    public let engineAction: (String) async throws -> Void
    public let isAvailable: (String) -> Bool
    @State private var confirmation: ConnectManifest.Control?
    @State private var busy = false
    @State private var errorMessage: String?

    public init(manifest: ConnectManifest, bindingFor: @escaping (String) -> Binding<Bool>?, slotFor: @escaping (String) -> AnyView?, hostAction: @escaping (String) -> Void, engineAction: @escaping (String) async throws -> Void, isAvailable: @escaping (String) -> Bool) {
        self.manifest = manifest; self.bindingFor = bindingFor; self.slotFor = slotFor; self.hostAction = hostAction; self.engineAction = engineAction; self.isAvailable = isAvailable
    }
    public var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            ForEach(manifest.sections) { section in
                GroupBox { VStack(alignment: .leading, spacing: 10) {
                    ForEach(section.controls) { control in row(control) }
                }.frame(maxWidth: .infinity, alignment: .leading) } label: { Text(section.title).font(.headline) }
            }
            if let errorMessage { Text(errorMessage).font(.caption).foregroundStyle(.red) }
        }
        .alert("Confirm Connect action", isPresented: Binding(get: { confirmation != nil }, set: { if !$0 { confirmation = nil } }), presenting: confirmation) { control in
            Button("Cancel", role: .cancel) { confirmation = nil }
            Button("Continue") { confirmation = nil; invoke(control) }
        } message: { control in Text(control.label) }
    }
    @ViewBuilder private func row(_ c: ConnectManifest.Control) -> some View {
        switch c.kind {
        case "text": Text(c.label).font(.caption).foregroundStyle(.secondary)
        case "toggle":
            if let key = c.binding, let binding = bindingFor(key) { Toggle(c.label, isOn: binding).disabled(!isAvailable(key)) }
            else { Text("Unavailable: \(c.label)").foregroundStyle(.secondary) }
        case "slot":
            if let slot = c.slot, let view = slotFor(slot) { view }
            else { Text("Unavailable: \(c.label)").foregroundStyle(.secondary) }
        case "button":
            if let action = c.action {
                Button(c.label) { if action.hasPrefix("engine.") || c.confirmation == true { confirmation = c } else { invoke(c) } }
                    .disabled(busy || !isAvailable(action))
            }
        default: EmptyView()
        }
    }
    private func invoke(_ c: ConnectManifest.Control) {
        guard let action = c.action, isAvailable(action), !busy else { return }
        if ConnectManifest.hostActions.contains(action) { hostAction(action); return }
        guard action.hasPrefix("engine."), c.confirmation == true else { return }
        busy = true; errorMessage = nil
        Task { defer { busy = false }; do { try await engineAction(action) } catch { errorMessage = error.localizedDescription } }
    }
}
