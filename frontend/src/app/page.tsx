"use client";

import { useRouter } from "next/navigation";
import { useEffect } from "react";
import { useAuth } from "@/lib/auth";

export default function Home() {
  const { user, ready } = useAuth();
  const router = useRouter();
  useEffect(() => {
    if (ready) router.replace(user ? "/trips" : "/login");
  }, [ready, user, router]);
  return <div className="flex flex-1 items-center justify-center text-slate-500">Loading…</div>;
}
