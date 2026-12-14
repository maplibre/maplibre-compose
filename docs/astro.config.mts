import { unified } from "@astrojs/markdown-remark";
import starlight from "@astrojs/starlight";
import { defineConfig } from "astro/config";
import starlightCopyButton from "starlight-copy-button";
import starlightKbd from "starlight-kbd";
import starlightLinksValidator from "starlight-links-validator";

import { publicDirectoryIndex } from "./src/integrations/public-directory-index";
import { remarkVersions } from "./src/plugins/remark-versions.mjs";

const base = "/maplibre-compose";

export default defineConfig({
  site: "https://maplibre.org",
  base,
  redirects: {
    "/android-surface": `${base}/presentation/`,
  },
  markdown: {
    processor: unified({
      remarkPlugins: [remarkVersions],
    }),
  },
  integrations: [
    publicDirectoryIndex(base),
    starlight({
      title: "MapLibre Compose",
      logo: {
        light: "./src/assets/maplibre-logo-square-for-light-bg.svg",
        dark: "./src/assets/maplibre-logo-square-for-dark-bg.svg",
      },
      editLink: {
        baseUrl: "https://github.com/maplibre/maplibre-compose/edit/main/docs/",
      },
      routeMiddleware: "./src/banner.ts",
      customCss: ["./src/styles/custom.css"],
      plugins: [
        starlightCopyButton(),
        starlightKbd({
          globalPicker: false,
          types: [{ id: "keys", label: "Keyboard", default: true }],
        }),
        // Generated static sites own these paths outside Astro's page tree.
        starlightLinksValidator({
          exclude: [`${base}/api/**`, `${base}/demo/app/**`],
        }),
      ],
      social: [
        {
          icon: "github",
          label: "GitHub",
          href: "https://github.com/maplibre/maplibre-compose",
        },
      ],
      sidebar: [
        { label: "Overview", link: "/" },
        { label: "Live demo", slug: "demo" },
        {
          label: "Guides",
          items: [
            { label: "Getting started", slug: "getting-started" },
            { label: "Platform setup", slug: "platform-setup" },
            { label: "Style the map", slug: "styling" },
            { label: "Control the camera", slug: "camera" },
            { label: "Add data to the map", slug: "layers" },
            { label: "Add images and icons", slug: "images" },
            { label: "Cluster points", slug: "clustering" },
            { label: "Show 3D buildings and relief", slug: "terrain" },
            { label: "Handle gestures and clicks", slug: "interaction" },
            { label: "Query and highlight features", slug: "features" },
            { label: "Overlay Compose UI", slug: "controls" },
            { label: "Show the user's location", slug: "location" },
            { label: "Add a layer type with a plugin", slug: "plugins" },
            { label: "Capture a map image", slug: "snapshotter" },
            { label: "Download maps for offline use", slug: "offline" },
            { label: "Rewrite or serve map requests", slug: "requests" },
            { label: "Present outside Compose UI", slug: "presentation" },
          ],
        },
        {
          label: "Concepts",
          items: [
            { label: "How the map composes", slug: "composition" },
            { label: "Expressions in Kotlin", slug: "expressions" },
          ],
        },
        {
          label: "API reference",
          link: "/api/",
          attrs: { target: "_blank", rel: "noopener noreferrer" },
        },
        {
          label: "Development",
          items: [
            { label: "API guidelines", slug: "api-guidelines" },
            { label: "Benchmarks", link: "/benchmarks/" },
            { label: "Code metrics", link: "/metrics/" },
          ],
        },
      ],
    }),
  ],
});
