import { useEffect, useRef, useState, type FormEvent } from 'react';
import { useMutation } from '@tanstack/react-query';
import { Link, useLocation } from 'react-router-dom';
import { Bot, ChevronDown, Send } from 'lucide-react';
import { CasePicker } from '../../components/common/CasePicker';
import { Button } from '../../components/ui/Button';
import { Drawer } from '../../components/ui/Dialog';
import { Alert } from '../../components/ui/Feedback';
import { Field, Textarea } from '../../components/ui/Input';
import { friendlyError } from '../../services/errors';
import { askCopilot } from '../../services/forensics';
import type { AssistantResponse } from '../../types/api';
import { EvidenceDrawer } from '../evidence/EvidenceDrawer';

type Exchange = { question: string; result: AssistantResponse };

export function CopilotDock() {
  const { pathname, search } = useLocation();
  const routeCase = Number(/^\/cases\/(\d+)(?:\/|$)/.exec(pathname)?.[1] ?? new URLSearchParams(search).get('caseId'));
  const [caseId, setCaseId] = useState<number>();
  const [open, setOpen] = useState(false);
  const [question, setQuestion] = useState('');
  const [history, setHistory] = useState<Record<number, Exchange[]>>({});
  const [evidenceId, setEvidenceId] = useState<number | null>(null);
  const lastAnswer = useRef<HTMLDivElement>(null);
  const exchanges = caseId ? history[caseId] : undefined;
  const run = useMutation({
    mutationFn: (input: { caseId: number; question: string; previousQuestions: string[] }) =>
      askCopilot(input.caseId, input.question, input.previousQuestions),
    onSuccess: (result, input) => {
      setHistory((current) => ({
        ...current,
        [input.caseId]: [...(current[input.caseId] ?? []), { question: input.question, result }].slice(-20)
      }));
      setQuestion('');
    }
  });

  useEffect(() => {
    if (open) lastAnswer.current?.scrollIntoView?.({ block: 'nearest' });
  }, [exchanges, open]);

  function submit(event: FormEvent) {
    event.preventDefault();
    const text = question.trim();
    if (caseId && text && !run.isPending) run.mutate({
      caseId, question: text, previousQuestions: (exchanges ?? []).slice(-2).reverse().map((exchange) => exchange.question)
    });
  }

  return (
    <>
      <Button className="fixed bottom-4 right-4 z-30 shadow-overlay print:hidden sm:bottom-6 sm:right-6"
        icon={<Bot className="h-5 w-5" aria-hidden />} aria-haspopup="dialog" onClick={() => {
          if (!run.isPending && Number.isSafeInteger(routeCase) && routeCase > 0 && routeCase !== caseId) {
            setCaseId(routeCase);
            setQuestion('');
            run.reset();
          }
          setOpen(true);
        }}>
        Copilot
      </Button>
      <Drawer open={open} onClose={() => setOpen(false)} title="Forensic AI Copilot"
        subtitle="Ask about the selected case and follow up in the same conversation."
        actions={<Link to={caseId ? `/assistant?caseId=${caseId}` : '/assistant'}
          onClick={() => setOpen(false)} className="text-sm text-brand-700 hover:underline">Case briefing</Link>}>
        <div className="flex h-full min-h-0 flex-col gap-3">
          <Field label="Investigation">
            {({ id }) => <CasePicker id={id} value={caseId} onChange={(value) => {
              if (run.isPending) return;
              setCaseId(value);
              setQuestion('');
              run.reset();
            }} />}
          </Field>
          <div role="log" aria-label="Copilot conversation" className="min-h-0 flex-1 space-y-4 overflow-y-auto">
            {!exchanges?.length && <div className="space-y-2 text-sm text-slate-600">
              <p>Select a case and ask about its imported evidence.</p>
              <p>To compare locations around a call, try “Were any devices near each other around call #123?” Use the call’s evidence number.</p>
            </div>}
            {exchanges?.map(({ question: asked, result }, index) => {
              const ids = [...new Set([...result.citations.map((citation) => citation.evidenceId),
                ...result.statements.flatMap((statement) => statement.evidenceIds)])];
              return <article key={index} className="space-y-2 text-sm">
                <p className="ml-8 rounded-xl bg-slate-100 p-3 font-medium text-slate-900 break-words">{asked}</p>
                <div className="space-y-3 rounded-xl border border-slate-200 p-4 text-slate-800">
                  {result.answer.split(/\n{2,}/).map((paragraph, i) => {
                    const [heading, detail] = paragraph.split('\n', 2);
                    return result.engine === 'local-case-analysis' && detail
                      ? <div key={i}>
                        <h3 className="font-semibold text-slate-900">{heading}</h3>
                        <p className="mt-0.5 break-words leading-relaxed">{detail}</p>
                      </div>
                      : <p key={i} className="whitespace-pre-wrap break-words leading-relaxed">{paragraph}</p>;
                  })}
                  {result.engine === 'case-analysis' && result.statements.length > 0 &&
                    <ul className="list-disc space-y-1 pl-4">
                      {result.statements.map((statement, i) => <li key={i}>{statement.text}</li>)}
                    </ul>}
                  {ids.length > 0 && <details className="group border-t border-slate-200 pt-2">
                    <summary className="flex cursor-pointer list-none items-center gap-2 rounded py-1 text-xs font-medium text-slate-700">
                      <ChevronDown className="h-4 w-4 transition-transform group-open:rotate-180" aria-hidden />
                      Supporting evidence ({ids.length})
                    </summary>
                    <div className="mt-2 flex max-h-40 flex-wrap gap-1.5 overflow-y-auto" aria-label="Source records">
                      {ids.map((id) => <button key={id} type="button" aria-label={`Open evidence ${id}`} onClick={() => {
                        setOpen(false);
                        setEvidenceId(id);
                      }} className="rounded border border-slate-200 px-2 py-1 text-xs text-brand-700 hover:bg-slate-100">
                        #{id}
                      </button>)}
                    </div>
                  </details>}
                  {result.engine === 'gemini' && <p className="text-xs text-slate-600">Answered by Gemini</p>}
                  {result.status === 'FALLBACK' && <p className="text-xs text-slate-600">Showing local keyword matches.</p>}
                  {result.limitations.length > 0 && <details className="text-xs text-slate-600">
                    <summary className="cursor-pointer py-1">How this was checked</summary>
                    <ul className="list-disc space-y-1 pl-4">
                      {result.limitations.map((limitation, i) => <li key={i}>{limitation}</li>)}
                    </ul>
                  </details>}
                </div>
              </article>;
            })}
            {run.isPending && <p role="status" className="text-sm text-slate-600">Reviewing case evidence…</p>}
            <div ref={lastAnswer} />
          </div>
          {run.isError && <Alert tone="danger">{friendlyError(run.error)}</Alert>}
          <form onSubmit={submit} className="shrink-0 space-y-2 border-t border-slate-200 pt-3">
            <Field label="Ask the Copilot">
              {(props) => <Textarea {...props} rows={2} maxLength={1000} value={question} disabled={!caseId || run.isPending}
                onChange={(event) => setQuestion(event.target.value)} onKeyDown={(event) => {
                  if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
                    event.preventDefault();
                    event.currentTarget.form?.requestSubmit();
                  }
                }} />}
            </Field>
            <Button type="submit" disabled={!caseId || !question.trim()} loading={run.isPending}
              icon={<Send className="h-4 w-4" aria-hidden />}>Send</Button>
          </form>
        </div>
      </Drawer>
      {evidenceId !== null && <EvidenceDrawer evidenceId={evidenceId} onSelect={setEvidenceId} onClose={() => {
        setEvidenceId(null);
        setOpen(true);
      }} />}
    </>
  );
}
