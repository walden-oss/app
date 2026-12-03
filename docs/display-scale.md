# Display scaling

Walden keeps the raster resolution and the Wayland output scale in the container’s display settings. Following the Android window applies the render percentage to its current dimensions. For example, a 3200-pixel window at 75% renders 2400 pixels. At 200% interface scale the client receives a 1200-unit logical width. Input and subsurfaces use the same coordinate conversion.

## Automatic scale

A nested desktop controls its own outputs. Walden observes its registry through the session’s runtime directory and saves the result for direct Android app windows. The monitor compares the current output mode with the logical size from `xdg-output`, accounts for rotation, and can use a surface’s fractional preference or the core integer scale. Selecting an explicit scale overrides automatic detection. Config-based installations use this protocol path.

When importing an existing rootfs, Walden can also read saved display settings before a desktop has run. Built-in rules use the same read-only rootfs access as the application catalog. The configured session identifies the relevant rules. With no session hint, independently discovered scales must agree. Conflicting outputs or an unrecognized desktop fall back to 100% until a live session supplies a scale. The original files stay in the guest. [Built-in rules](../app/src/main/assets/display/output-scale.xml)

## Adding a cold-import rule

Each `source` declares session names, a format, one or more guest paths in fallback order and XPath selectors. The first selector that yields usable values wins for that file. Roots without a known session can match a saved file by its path. A rule can resolve includes relative to the containing file. Reads and directory expansion are bounded. The rule file is distributed with Walden, independently of install presets.

For a compositor that saves a line such as `output-density 1.25`, an entry can look like this.

```xml
<source sessions="example example-session" format="lines">
    <path>${XDG_CONFIG_HOME}/example/display.conf</path>
    <select>/lines/line[starts-with(., 'output-density ')]</select>
    <capture>^output-density ([0-9.]+)$</capture>
</source>
```

XML selectors operate on the original document. JSON object keys become elements and array items carry a zero-based `index` attribute. INI sections contain named keys with a `value` attribute. The KDL reader exposes node names, nesting and the first positional argument through `@arg`. Text selectors can extract the first capture group of a regular expression. A source with `reciprocal="true"` converts inverse transforms such as those saved by XRandR. Rules only accept scale factors from 0.5 to 4.
