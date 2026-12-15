/**
 * Sandboxed Microsoft Office ({@code .xlsx}, {@code .docx}, {@code .pptx}), CSV, template rendering,
 * and LLM/WebAuto tool plug-in for WebViewer exposing {@code window.office}.
 */
module Office {
    requires java.desktop;
    requires java.xml;

    requires ken.mizoguch.webviewer.plugin.api;
    requires ken.mizoguch.webviewer.plugin.kit;

    requires javafx.base;
    requires javafx.graphics;
    requires javafx.web;

    requires com.google.gson;
    requires org.apache.poi.poi;
    requires org.apache.poi.ooxml;
    requires org.apache.poi.ooxml.schemas;
    requires org.apache.xmlbeans;
}
