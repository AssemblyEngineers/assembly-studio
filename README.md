<h1>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/images/assembly-studio-dark.svg">
    <img src="docs/images/assembly-studio-light.svg" alt="Assembly Studio" height="72">
  </picture>
</h1>

[![CI status](https://img.shields.io/github/actions/workflow/status/AssemblyEngineers/assembly-studio/verify.yml?branch=main&label=CI)](https://github.com/AssemblyEngineers/assembly-studio/actions/workflows/verify.yml?query=branch%3Amain)
[![Latest release](https://img.shields.io/github/v/release/AssemblyEngineers/assembly-studio?filter=!*api*&label=release&color=c93a28)](https://github.com/AssemblyEngineers/assembly-studio/releases)
[![Apache License 2.0](https://img.shields.io/github/license/AssemblyEngineers/assembly-studio?label=license&color=blue)](LICENSE)

Assembly Studio is the desktop app for [Assembly Engine](https://github.com/AssemblyEngineers/assembly-engine),
which builds in Minecraft from code. It shows your design files next to a 3D view of the terrain,
so you can see what a line of text will build before a single block changes.

[Website](https://assemblyengine.org) ·
[Install Studio](https://assemblyengine.org/docs/latest/guides/install-studio/) ·
[Documentation](https://assemblyengine.org/docs/latest/) ·
[Releases](https://github.com/AssemblyEngineers/assembly-studio/releases)

<img src="docs/images/studio.jpg" alt="Assembly Studio with the design file of a teahouse on the left and the teahouse beside a lake in 3D on the right">

## Install

You need a Mac with Apple silicon and macOS 12 or later. With [Homebrew](https://brew.sh):

```sh
brew install --cask AssemblyEngineers/tap/assembly-studio
```

Or download the newest disk image from the
[releases](https://github.com/AssemblyEngineers/assembly-studio/releases) and drag
Assembly Studio onto the Applications folder. The engine comes with the app. There is no version
for Windows, Linux or Intel Macs yet.

Then choose **Open sample** on the welcome screen. It opens a small pavilion that you can explore
without a Minecraft server.

## What you can do with it

- Edit design files beside a 3D view. Click a block to select the element it belongs to, and jump
  from one problem to the next.
- Review a plan before it touches the world. Studio shows which blocks would change, and asks you
  to confirm before the engine applies anything.
- Draw in the 3D view with tools from [extensions](https://assemblyengine.org/extensions/). Studio
  writes the design file for you.
- Pin notes to a place in the build.
- Work with a coding agent. Studio shows you its edits, and you keep or undo them.

To build in your own world, [connect a server](https://assemblyengine.org/docs/latest/guides/connect-a-server/).

## Status

Assembly Studio is under active development. Try it on a copy of your world first, and keep a
backup.

## Working on Studio

You need Java 25. From a checkout, `./launch` builds and opens the app.

- [Working on Assembly Studio](docs/development.md): running, building, testing and layout
- [Design system](docs/design-system.md): colors, type and spacing
- [Releasing](docs/releasing.md): how a version goes out
- [Studio modules](https://assemblyengine.org/docs/latest/extensions/studio-module/): how an
  extension adds its own tools to Studio
- [Contributor instructions](AGENTS.md): the rules of this repository

Report a bug or suggest an idea in the
[issues](https://github.com/AssemblyEngineers/assembly-studio/issues).

## License

[Apache License 2.0](LICENSE)
