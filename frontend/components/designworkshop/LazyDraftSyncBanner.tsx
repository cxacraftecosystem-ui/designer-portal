"use client";

import dynamic from "next/dynamic";

function NothingToShow() {
  return null;
}

export const DesignWorkshopDraftBanner = dynamic(
  () =>
    import("@/components/designworkshop/DraftSyncBanner")
      .then((module) => module.DesignWorkshopDraftBanner)
      .catch(() => NothingToShow),
  { ssr: false }
);
