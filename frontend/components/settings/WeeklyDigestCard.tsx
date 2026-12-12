"use client";

import Link from "next/link";
import { useEffect, useState } from "react";
import { CalendarClock } from "lucide-react";

import { useAuth } from "@/components/AuthProvider";
import { ToggleRowSkeleton } from "@/components/settings/ToggleRowSkeleton";
import { ActionGroup } from "@/components/ui/ActionGroup";
import { Skeleton } from "@/components/ui/Skeleton";
import { Toggle } from "@/components/ui/Toggle";
import { isAdmin, isDirectorateTier, isInspectorTier } from "@/lib/permissions";
import {
  DIGEST_DESCRIPTION,
  DIGEST_LABEL,
  DIGEST_SWITCH,
  LATEST_LINK,
  digestCardView,
  fetchDigestPreference,
  optimistic,
  toggleDigest,
  type DigestPreference
} from "@/lib/weeklyDigest";

function DigestHeading() {
  return (
    <div className="flex items-center gap-2.5">
      <span className="grid h-8 w-8 place-items-center rounded-md bg-purple-950 text-purple-100">
        <CalendarClock className="h-4 w-4" aria-hidden />
      </span>
      <h2 id="weekly-digest-heading" className="font-display font-bold text-ink-900">
        {DIGEST_LABEL}
      </h2>
    </div>
  );
}

function WeeklyDigestSkeleton() {
  return (
    <section className="panel p-5" aria-labelledby="weekly-digest-heading" aria-busy="true">
      <DigestHeading />
      <ToggleRowSkeleton className="mt-2" label={DIGEST_SWITCH} description={DIGEST_DESCRIPTION} />
      <Skeleton className="mx-auto mt-2 h-5 w-48" />
      <Skeleton className="mt-3 h-5 w-48" />
    </section>
  );
}

export function WeeklyDigestCard() {
  const { user } = useAuth();
  const [state, setState] = useState<DigestPreference | null>(null);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let live = true;
    void fetchDigestPreference().then((answer) => {
      if (live) setState(answer);
    });
    return () => {
      live = false;
    };
  }, []);

  const view = digestCardView(state);
  if (!state) return isInspectorTier(user) || isDirectorateTier(user) || isAdmin(user) ? <WeeklyDigestSkeleton /> : null;
  if (!view) return null;

  async function change(next: boolean) {
    if (!state) return;
    const before = state;
    setState(optimistic(before, next));
    setSaving(true);
    setError(null);
    const outcome = await toggleDigest(before, next);
    setState(outcome.state);
    setError(outcome.error);
    setSaving(false);
  }

  return (
    <section className="panel p-5" aria-labelledby="weekly-digest-heading">
      <DigestHeading />
      <Toggle
        className="mt-2"
        label={DIGEST_SWITCH}
        description={`${view.description} ${view.channel}`}
        checked={state.enabled}
        busy={saving}
        onChange={(next) => void change(next)}
        testId="weekly-digest-switch"
      />
      {view.latestHref ? (
        <ActionGroup className="mt-2">
          <Link href={view.latestHref} className="text-sm font-medium text-purple-700 hover:underline dark:text-purple-300">
            {LATEST_LINK}
          </Link>
        </ActionGroup>
      ) : null}
      <p className="pt-3 text-xs leading-5 text-ink-500" role="status">
        {error ?? (saving ? "Saving to your account..." : "Saved to your account automatically.")}
      </p>
    </section>
  );
}
