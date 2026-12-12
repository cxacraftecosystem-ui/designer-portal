"use client";

import dynamic from "next/dynamic";

function NothingToShow() {
  return null;
}

export const OutboxBanner = dynamic(
  () =>
    import("@/components/OutboxBanner")
      .then((module) => module.OutboxBanner)
      .catch(() => NothingToShow),
  { ssr: false }
);
