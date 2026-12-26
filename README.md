[![Release](https://jitpack.io/v/umjammer/vavi-sound-aac.svg)](https://jitpack.io/#umjammer/vavi-sound-aac)
[![Java CI](https://github.com/umjammer/vavi-sound-aac/actions/workflows/maven.yml/badge.svg)](https://github.com/umjammer/vavi-sound-aac/actions/workflows/maven.yml)
[![CodeQL](https://github.com/umjammer/vavi-sound-aac/actions/workflows/codeql.yml/badge.svg)](https://github.com/umjammer/vavi-sound-aac/actions/workflows/codeql.yml)
![Java](https://img.shields.io/badge/Java-25-b07219)
[![Parent](https://img.shields.io/badge/Parent-vavi--sound--sandbox-pink)](https://github.com/umjammer/vavi-sound-sandbox)

# vavi-sound-aac

<img alt="logo" src="src/test/resources/duke_aac.png" width="160" />

Pure Java AAC decoder (Java Sound SPI) powered by [JAADec](https://github.com/DV8FromTheWorld/JAADec).

## Install

* https://jitpack.io/#/umjammer/vavi-sound-aac

## Usage

```java
var aacAis = AudioSystem.getAudioInputStream(new BufferedInputStream(Files.newInputStream(aac)));
var inFormat = sourceAis.getFormat();
var outFormat = new AudioFormat(44100, 16, 2, true, false);
var pcmAis = AudioSystem.getAudioInputStream(outFormat, aacAis);
var line = (SourceDataLine) AudioSystem.getLine(new DataLine.Info(SourceDataLine.class, pcmAis.getFormat()));
line.open(pcmAis.getFormat());
line.start();
var buffer = new byte[line.getBufferSize()];
int bytesRead;
while ((bytesRead = pcmAis.read(buffer)) != -1) {
  line.write(buffer, 0, bytesRead);
}
line.drain();
```

### system property

 * `net.sourceforge.jaad.bufferSize` ... max buffer size for parsing aac. default is 20MiB 

### ⚠️ note

 * when you use `AudioSystem.getAudioInputStream(InputStream)` for formats other than aac,
   you should wrap the input in a `BufferedInputStream` with a sufficiently large buffer.
   (see `net.sourceforge.jaad.bufferSize`)
   this is because the provided `InputStream` often has a small internal buffer,
   and the spi cannot increase it on its own.
 * for `AudioSystem.getAudioInputStream(URL)` and `AudioSystem.getAudioInputStream(File)`,
   the buffering is handled automatically.

### jvm args

```
--add-opens java.base/java.io=ALL-UNNAMED
--add-opens java.base/sun.nio.ch=ALL-UNNAMED
```

## References

 * [jpcsp](https://github.com/jpcsp/jpcsp/tree/master/src/jpcsp/media/codec/aac)

## TODO

 * ~~rename project into vavi-sound-aac~~
 * patches
   * ~~https://github.com/Tianscar/jaac/commit/cf9b24f55fcd8f77ae76c42cac87602fdb0382a8~~
   * ~~https://github.com/Tianscar/jaac/commit/bbaaec277d6620e0233561d02185f2e901970480~~

---

# [Original](https://github.com/DV8FromTheWorld/JAADec)

## JAADec

**This is a fork of https://sourceforge.net/projects/jaadec/ 
containing fixes to make it play nice with other Java Sound Providers.**

The original project was licensed under Public Domain
and as such this fork is also licensed under Public Domain. Use as you like!

JAAD is an AAC decoder and MP4 demultiplexer library written completely in Java.
It uses no native libraries, is platform-independent and portable.
It can read MP4 container from almost every input-stream (files, network sockets etc.)
and decode AAC-LC (Low Complexity) and HE-AAC (High Efficiency/AAC+).

---

<sub>image designed by @umjammer, drawn by nano banana</sub>
