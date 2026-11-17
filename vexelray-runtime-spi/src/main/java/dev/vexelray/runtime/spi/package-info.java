/**
 * The profile SPI: what a kind of executable contributes to the runtime's processor (clean-slate plan §2.2, §2.8).
 *
 * <p>JDK-only, on the processor path. A profile is data plus a few hooks: its phases, its host's roots and hand-backs,
 * its refusals, its settings source, its view binding, its trusted values, its own annotations and checks, its run
 * modes and its lifecycle stages. Everything is named by string, so a profile never pulls its host onto javac's path.
 */
package dev.vexelray.runtime.spi;
