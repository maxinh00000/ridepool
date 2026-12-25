import { Suspense } from "react";
import { GroupView } from "./GroupView";

export const metadata = { title: "Group" };

// The group id is only known at request time. With Cache Components on, reading it must happen
// inside a Suspense boundary so Next can prerender the static shell around it.
export default function GroupPage() {
  return (
    <Suspense fallback={<div className="flex flex-1 items-center justify-center text-slate-500">Loading…</div>}>
      <GroupView />
    </Suspense>
  );
}
