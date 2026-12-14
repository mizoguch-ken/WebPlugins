/**
 * Web automation plug-in for WebViewer exposing {@code window.webauto} for dual-engine
 * (JavaFX WebView + Chrome/Edge CDP) scripted workflows and LLM-assisted browser control.
 */
module WebAuto {
    requires java.desktop;
    requires java.net.http;

    requires ken.mizoguch.webviewer.plugin.api;
    requires ken.mizoguch.webviewer.plugin.kit;

    requires javafx.base;
    requires javafx.controls;
    requires javafx.graphics;
    requires javafx.swing;
    requires javafx.web;
    requires jdk.jsobject;

    requires com.google.gson;
}
