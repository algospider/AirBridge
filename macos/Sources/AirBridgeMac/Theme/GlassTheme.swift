import AppKit
import SwiftUI

enum ObsGlass {
    static let canvasWash = Color(red: 0.032, green: 0.048, blue: 0.068).opacity(0.68)
    static let surface = Color(red: 0.075, green: 0.105, blue: 0.145).opacity(0.56)
    static let surfaceElevated = Color(red: 0.102, green: 0.145, blue: 0.195).opacity(0.62)
    static let hairline = Color.white.opacity(0.11)
    static let divider = Color.white.opacity(0.07)

    static let accent = Color(red: 0.486, green: 0.776, blue: 0.973)
    static let accentText = Color(red: 0.024, green: 0.075, blue: 0.118)
    static let live = Color(red: 0.361, green: 0.878, blue: 0.659)
    static let paused = Color(red: 0.941, green: 0.720, blue: 0.420)
    static let danger = Color(red: 0.941, green: 0.541, blue: 0.541)
    static let dangerBg = Color(red: 0.24, green: 0.08, blue: 0.10).opacity(0.75)

    static let textPrimary = Color(red: 0.955, green: 0.970, blue: 0.985)
    static let textSecondary = Color(red: 0.575, green: 0.640, blue: 0.705)
    static let textMuted = Color(red: 0.380, green: 0.455, blue: 0.530)

    static let specularRim = LinearGradient(
        stops: [
            .init(color: Color.white.opacity(0.30), location: 0.0),
            .init(color: Color.white.opacity(0.06), location: 0.48),
            .init(color: Color.white.opacity(0.14), location: 1.0),
        ],
        startPoint: .topLeading,
        endPoint: .bottomTrailing
    )
}

struct VisualEffectGlass: NSViewRepresentable {
    var material: NSVisualEffectView.Material = .underWindowBackground
    var blendingMode: NSVisualEffectView.BlendingMode = .behindWindow

    func makeNSView(context: Context) -> NSVisualEffectView {
        let v = NSVisualEffectView()
        v.material = material
        v.blendingMode = blendingMode
        v.state = .active
        return v
    }

    func updateNSView(_ nsView: NSVisualEffectView, context: Context) {
        nsView.material = material
        nsView.blendingMode = blendingMode
    }
}

struct AmbientGlassBackdrop: View {
    var body: some View {
        ZStack {
            VisualEffectGlass(material: .underWindowBackground, blendingMode: .behindWindow)
                .ignoresSafeArea()
            ObsGlass.canvasWash
                .ignoresSafeArea()

            // Subtle refracted ambient spheres behind frosted panels
            Circle()
                .fill(ObsGlass.accent.opacity(0.14))
                .frame(width: 420, height: 420)
                .blur(radius: 90)
                .offset(x: 260, y: -180)

            Circle()
                .fill(ObsGlass.live.opacity(0.08))
                .frame(width: 340, height: 340)
                .blur(radius: 95)
                .offset(x: -240, y: 200)
        }
    }
}

struct GlassPanel<Content: View>: View {
    let cornerRadius: CGFloat
    let content: () -> Content

    init(cornerRadius: CGFloat = 16, @ViewBuilder content: @escaping () -> Content) {
        self.cornerRadius = cornerRadius
        self.content = content
    }

    var body: some View {
        content()
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            .background(ObsGlass.surface, in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .strokeBorder(ObsGlass.specularRim, lineWidth: 1)
            )
            .shadow(color: Color.black.opacity(0.24), radius: 16, x: 0, y: 8)
    }
}

private struct GlassPressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.96 : 1.0)
            .opacity(configuration.isPressed ? 0.82 : 1.0)
            .animation(.easeOut(duration: 0.12), value: configuration.isPressed)
    }
}

struct GlassActionButton: View {
    let title: String
    let icon: String?
    let primary: Bool
    var disabled: Bool = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 5) {
                if let icon {
                    Image(systemName: icon)
                        .font(.system(size: 11, weight: .medium))
                }
                Text(title)
                    .font(.system(size: 12, weight: .medium))
            }
            .foregroundStyle(disabled ? ObsGlass.textMuted : (primary ? ObsGlass.accentText : ObsGlass.textPrimary))
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .background(
                disabled ? ObsGlass.surfaceElevated.opacity(0.4) : (primary ? ObsGlass.accent : ObsGlass.surfaceElevated),
                in: Capsule()
            )
            .overlay(
                Capsule().strokeBorder(
                    primary ? AnyShapeStyle(Color.white.opacity(0.28)) : AnyShapeStyle(ObsGlass.specularRim),
                    lineWidth: 1
                )
            )
        }
        .buttonStyle(GlassPressStyle())
        .disabled(disabled)
    }
}

struct GlassIconButton: View {
    let systemName: String
    var label: String? = nil
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: systemName)
                .font(.system(size: 11, weight: .medium))
                .foregroundStyle(ObsGlass.textSecondary)
                .frame(width: 26, height: 26)
                .background(ObsGlass.surfaceElevated, in: Circle())
                .overlay(Circle().strokeBorder(ObsGlass.specularRim, lineWidth: 1))
        }
        .buttonStyle(GlassPressStyle())
        .accessibilityLabel(label ?? systemName)
        .help(label ?? "")
    }
}

func formatByteCount(_ n: Int64) -> String {
    ByteCountFormatter.string(fromByteCount: n, countStyle: .file)
}
