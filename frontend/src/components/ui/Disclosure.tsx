import { ChevronDown } from 'lucide-react';
import type { ReactNode } from 'react';

export function Disclosure({ title, hint, children }: { title: string; hint?: string; children: ReactNode }) {
  return (
    <details className="group/disclosure">
      <summary className="flex cursor-pointer list-none items-center justify-between gap-3 px-4 py-3 text-sm font-semibold text-slate-900 marker:content-none [&::-webkit-details-marker]:hidden sm:px-5">
        <span className="min-w-0 break-words">{title}
          {hint && <span className="ml-2 text-xs font-normal text-slate-600">{hint}</span>}
        </span>
        <ChevronDown className="h-4 w-4 shrink-0 text-slate-600 group-open/disclosure:rotate-180" aria-hidden />
      </summary>
      <div className="border-t border-slate-100">{children}</div>
    </details>
  );
}
