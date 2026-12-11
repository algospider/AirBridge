#!/usr/bin/env swift
import AppKit
import Foundation
import QuartzCore

guard CommandLine.arguments.count >= 2 else {
    fputs("Usage: make-icns.swift <output.icns> [preview.png]\n", stderr)
    exit(1)
}

let outIcnsPath = CommandLine.arguments[1]
let previewPngPath = CommandLine.arguments.count >= 3 ? CommandLine.arguments[2] : nil

func continuousSquirclePath(rect: CGRect, cornerRadius r: CGFloat) -> CGPath {
    // Use CoreAnimation's native continuous superellipse curvature via CALayer, or Bezier approximation
    let p = CGMutablePath()
    let k: CGFloat = r * 1.28
    let minX = rect.minX, maxX = rect.maxX
    let minY = rect.minY, maxY = rect.maxY

    p.move(to: CGPoint(x: minX + k, y: minY))
    p.addLine(to: CGPoint(x: maxX - k, y: minY))
    p.addCurve(
        to: CGPoint(x: maxX, y: minY + k),
        control1: CGPoint(x: maxX - r * 0.42, y: minY),
        control2: CGPoint(x: maxX, y: minY + r * 0.42)
    )
    p.addLine(to: CGPoint(x: maxX, y: maxY - k))
    p.addCurve(
        to: CGPoint(x: maxX - k, y: maxY),
        control1: CGPoint(x: maxX, y: maxY - r * 0.42),
        control2: CGPoint(x: maxX - r * 0.42, y: maxY)
    )
    p.addLine(to: CGPoint(x: minX + k, y: maxY))
    p.addCurve(
        to: CGPoint(x: minX, y: maxY - k),
        control1: CGPoint(x: minX + r * 0.42, y: maxY),
        control2: CGPoint(x: minX, y: maxY - r * 0.42)
    )
    p.addLine(to: CGPoint(x: minX, y: minY + k))
    p.addCurve(
        to: CGPoint(x: minX + k, y: minY),
        control1: CGPoint(x: minX, y: minY + r * 0.42),
        control2: CGPoint(x: minX + r * 0.42, y: minY)
    )
    p.closeSubpath()
    return p
}

func renderIcon(size: Int) -> NSBitmapImageRep {
    let s = CGFloat(size)
    let rep = NSBitmapImageRep(
        bitmapDataPlanes: nil,
        pixelsWide: size,
        pixelsHigh: size,
        bitsPerSample: 8,
        samplesPerPixel: 4,
        hasAlpha: true,
        isPlanar: false,
        colorSpaceName: .deviceRGB,
        bytesPerRow: 0,
        bitsPerPixel: 0
    )!
    rep.size = NSSize(width: s, height: s)

    NSGraphicsContext.saveGraphicsState()
    let ctx = NSGraphicsContext(bitmapImageRep: rep)!
    NSGraphicsContext.current = ctx
    let cg = ctx.cgContext
    cg.setAllowsAntialiasing(true)
    cg.setShouldAntialias(true)

    // Top-down coordinates
    cg.translateBy(x: 0, y: s)
    cg.scaleBy(x: 1, y: -1)

    let inset = s * (100.0 / 1024.0)
    let boxRect = CGRect(x: inset, y: inset, width: s - inset * 2.0, height: s - inset * 2.0)
    let radius = boxRect.width * 0.2237
    let squircle = continuousSquirclePath(rect: boxRect, cornerRadius: radius)

    // Subtle Apple icon shadow
    cg.saveGState()
    cg.setShadow(
        offset: CGSize(width: 0, height: -s * (14.0 / 1024.0)),
        blur: s * (26.0 / 1024.0),
        color: NSColor.black.withAlphaComponent(0.36).cgColor
    )
    cg.addPath(squircle)
    cg.setFillColor(NSColor(red: 0.045, green: 0.118, blue: 0.175, alpha: 1.0).cgColor)
    cg.fillPath()
    cg.restoreGState()

    // Clip to continuous squircle
    cg.saveGState()
    cg.addPath(squircle)
    cg.clip()

    let space = CGColorSpaceCreateDeviceRGB()
    let bgColors = [
        NSColor(red: 0.039, green: 0.106, blue: 0.165, alpha: 1.0).cgColor,
        NSColor(red: 0.075, green: 0.225, blue: 0.290, alpha: 1.0).cgColor,
        NSColor(red: 0.110, green: 0.345, blue: 0.400, alpha: 1.0).cgColor,
    ] as CFArray
    let bgGrad = CGGradient(colorsSpace: space, colors: bgColors, locations: [0.0, 0.55, 1.0])!
    cg.drawLinearGradient(
        bgGrad,
        start: CGPoint(x: boxRect.minX, y: boxRect.minY),
        end: CGPoint(x: boxRect.maxX, y: boxRect.maxY),
        options: []
    )

    // Soft glass refraction highlight
    let glowColors = [
        NSColor(red: 0.486, green: 0.855, blue: 1.0, alpha: 0.24).cgColor,
        NSColor(red: 0.486, green: 0.855, blue: 1.0, alpha: 0.0).cgColor,
    ] as CFArray
    let glowGrad = CGGradient(colorsSpace: space, colors: glowColors, locations: [0.0, 1.0])!
    cg.drawRadialGradient(
        glowGrad,
        startCenter: CGPoint(x: s * 0.5, y: s * 0.26),
        startRadius: 0,
        endCenter: CGPoint(x: s * 0.5, y: s * 0.32),
        endRadius: boxRect.width * 0.56,
        options: []
    )

    // Continuous 45-degree specular rim inset cleanly inside squircle
    let rimW = max(1.0, s * (3.0 / 1024.0))
    let rimRect = boxRect.insetBy(dx: rimW, dy: rimW)
    let rimPath = continuousSquirclePath(rect: rimRect, cornerRadius: max(2.0, radius - rimW))
    cg.saveGState()
    cg.addPath(rimPath)
    cg.setLineWidth(rimW)
    cg.replacePathWithStrokedPath()
    cg.clip()
    let rimColors = [
        NSColor.white.withAlphaComponent(0.32).cgColor,
        NSColor.white.withAlphaComponent(0.06).cgColor,
        NSColor(red: 0.541, green: 0.886, blue: 1.0, alpha: 0.20).cgColor,
    ] as CFArray
    let rimGrad = CGGradient(colorsSpace: space, colors: rimColors, locations: [0.0, 0.5, 1.0])!
    cg.drawLinearGradient(
        rimGrad,
        start: CGPoint(x: boxRect.minX, y: boxRect.minY),
        end: CGPoint(x: boxRect.maxX, y: boxRect.maxY),
        options: []
    )
    cg.restoreGState()

    // Centered AirBridge wireless emblem (mapped from 108x108 grid with optical symmetry)
    let glyphScale = s * (8.6 / 1024.0)
    cg.saveGState()
    cg.translateBy(x: s * 0.5, y: s * 0.5)
    cg.scaleBy(x: glyphScale, y: glyphScale)
    cg.translateBy(x: -54.0, y: -54.0)

    cg.setShadow(
        offset: CGSize(width: 0, height: -s * (3.0 / 1024.0)),
        blur: s * (12.0 / 1024.0),
        color: NSColor(red: 0.0, green: 0.05, blue: 0.10, alpha: 0.32).cgColor
    )

    cg.setLineCap(.round)
    cg.setLineJoin(.round)
    cg.setLineWidth(5.5)

    // Outer white wireless arc
    cg.beginPath()
    cg.move(to: CGPoint(x: 34, y: 47))
    cg.addCurve(to: CGPoint(x: 54, y: 28), control1: CGPoint(x: 34, y: 36), control2: CGPoint(x: 43, y: 28))
    cg.addCurve(to: CGPoint(x: 74, y: 47), control1: CGPoint(x: 65, y: 28), control2: CGPoint(x: 74, y: 36))
    cg.setStrokeColor(NSColor.white.cgColor)
    cg.strokePath()

    // Inner cyan (#8AE2FF) arc
    cg.beginPath()
    cg.move(to: CGPoint(x: 43, y: 49))
    cg.addCurve(to: CGPoint(x: 54, y: 38), control1: CGPoint(x: 43, y: 43), control2: CGPoint(x: 48, y: 38))
    cg.addCurve(to: CGPoint(x: 65, y: 49), control1: CGPoint(x: 60, y: 38), control2: CGPoint(x: 65, y: 43))
    cg.setStrokeColor(NSColor(red: 0.541, green: 0.886, blue: 1.0, alpha: 1.0).cgColor)
    cg.strokePath()

    // Symmetric frosted-white bridge hub block
    let barRect = CGRect(x: 30, y: 58, width: 48, height: 21)
    let barPath = CGPath(roundedRect: barRect, cornerWidth: 6.0, cornerHeight: 6.0, transform: nil)
    cg.addPath(barPath)
    cg.setFillColor(NSColor.white.cgColor)
    cg.fillPath()

    // Symmetrical rounded slots centered around x = 54
    cg.setShadow(offset: .zero, blur: 0, color: nil)
    cg.setFillColor(NSColor(red: 0.045, green: 0.118, blue: 0.175, alpha: 1.0).cgColor)
    cg.addPath(CGPath(roundedRect: CGRect(x: 39.5, y: 65.5, width: 9.5, height: 6.0), cornerWidth: 2.0, cornerHeight: 2.0, transform: nil))
    cg.fillPath()
    cg.addPath(CGPath(roundedRect: CGRect(x: 59.0, y: 65.5, width: 9.5, height: 6.0), cornerWidth: 2.0, cornerHeight: 2.0, transform: nil))
    cg.fillPath()

    cg.restoreGState()
    cg.restoreGState()
    NSGraphicsContext.restoreGraphicsState()
    return rep
}

func writePng(_ rep: NSBitmapImageRep, to path: String) throws {
    guard let data = rep.representation(using: .png, properties: [:]) else {
        throw NSError(domain: "make-icns", code: 2)
    }
    try data.write(to: URL(fileURLWithPath: path))
}

let tmpDir = FileManager.default.temporaryDirectory.appendingPathComponent("AirBridge-\(UUID().uuidString).iconset")
try FileManager.default.createDirectory(at: tmpDir, withIntermediateDirectories: true)
defer { try? FileManager.default.removeItem(at: tmpDir) }

let specs: [(Int, String)] = [
    (16, "icon_16x16.png"),
    (32, "icon_16x16@2x.png"),
    (32, "icon_32x32.png"),
    (64, "icon_32x32@2x.png"),
    (128, "icon_128x128.png"),
    (256, "icon_128x128@2x.png"),
    (256, "icon_256x256.png"),
    (512, "icon_256x256@2x.png"),
    (512, "icon_512x512.png"),
    (1024, "icon_512x512@2x.png"),
]

var previewRep: NSBitmapImageRep?
for (px, filename) in specs {
    let rep = renderIcon(size: px)
    try writePng(rep, to: tmpDir.appendingPathComponent(filename).path)
    if px == 1024 { previewRep = rep }
}

if let p = previewPngPath, let rep = previewRep {
    try FileManager.default.createDirectory(
        at: URL(fileURLWithPath: p).deletingLastPathComponent(),
        withIntermediateDirectories: true
    )
    try writePng(rep, to: p)
}

let outUrl = URL(fileURLWithPath: outIcnsPath)
try FileManager.default.createDirectory(at: outUrl.deletingLastPathComponent(), withIntermediateDirectories: true)
let proc = Process()
proc.executableURL = URL(fileURLWithPath: "/usr/bin/iconutil")
proc.arguments = ["-c", "icns", tmpDir.path, "-o", outIcnsPath]
try proc.run()
proc.waitUntilExit()
if proc.terminationStatus != 0 {
    fputs("iconutil failed with exit code \(proc.terminationStatus)\n", stderr)
    exit(proc.terminationStatus)
}
