// // License & Terms
//
// This file is part of **Cascara macOS Files**.
//
// **Cascara macOS Files** is free software: you can redistribute
// it and/or modify them without restriction under the terms of
// the MIT License.
//
// This program is distributed in the hope that it will be useful,
// but WITHOUT ANY WARRANTY; without even the implied warranty of
// MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
// MIT License for more details.

/**
 * A clean, modular, JNA-powered bridge for handling macOS FileOpen events in JavaFX and Swing.
 */
module cascara.macos.files {
    requires com.sun.jna;
    requires java.logging;
    exports io.github.qishr.cascara.macos.files;
    opens io.github.qishr.cascara.macos.files to com.sun.jna;
}
