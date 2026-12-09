import { useEffect, useState, type FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import { Search } from 'lucide-react';
import { useDebounce } from '../../hooks/useDebounce';
import { getCases } from '../../services/forensics';

const listSearch: Record<string, [string, string]> = {
  devices: ['/devices', 'Search devices'],
  evidence: ['/evidence', 'Search evidence'],
  reports: ['/reports', 'Search reports'],
  audit: ['/audit', 'Search audit log'],
  users: ['/users', 'Search users']
};

const analysisSearch: Record<string, string> = {
  timeline: 'Search timeline by entity',
  relationships: 'Find an entity',
  assistant: 'Search case evidence',
  geospatial: 'Search location evidence',
  communications: 'Search communications'
};

export function WorkspaceSearch() {
  const location = useLocation();
  const navigate = useNavigate();
  const module = location.pathname.split('/')[1];
  const params = new URLSearchParams(location.search);
  const needsCase = module === 'processing' || (Boolean(analysisSearch[module]) && !params.get('caseId'));
  const [path, label] = needsCase ? [`/${module}`, module === 'processing' ? 'Find processing jobs by case' : 'Find a case for analysis']
    : analysisSearch[module] ? [`/${module}`, analysisSearch[module]]
    : listSearch[module] ?? ['/cases', 'Search cases'];
  const [value, setValue] = useState(params.get('search') ?? '');
  const [showMatches, setShowMatches] = useState(false);
  const term = value.trim();
  const debounced = useDebounce(term);
  const matches = useQuery({
    queryKey: ['cases', 'header-search', debounced],
    queryFn: () => getCases({ search: debounced, page: 0, size: 6 }),
    enabled: needsCase && showMatches && debounced.length > 0
  });

  useEffect(() => {
    setValue(new URLSearchParams(location.search).get('search') ?? '');
    setShowMatches(false);
  }, [location.pathname, location.search]);

  function submit(event: FormEvent) {
    event.preventDefault();
    if (needsCase) {
      setShowMatches(Boolean(term));
      return;
    }
    const next = new URLSearchParams(path === location.pathname ? location.search : '');
    if (term) next.set('search', term);
    else next.delete('search');
    navigate({ pathname: path, search: next.toString() });
  }

  return (
    <div className="relative order-last min-w-0 basis-full md:order-none md:max-w-lg md:flex-1 md:basis-auto">
      <form role="search" onSubmit={submit} onKeyDown={(event) => { if (event.key === 'Escape') setShowMatches(false); }}>
        <label className="sr-only" htmlFor="workspace-search">{label}</label>
        <input id="workspace-search" type="search" className="input workspace-search-input h-9 pr-10"
          value={value} placeholder={label} autoComplete="off"
          onFocus={() => setShowMatches(needsCase)}
          onChange={(event) => { setValue(event.target.value); setShowMatches(needsCase); }} />
        <button type="submit" aria-label="Run search" className="absolute right-1 top-0.5 grid h-8 w-8 place-items-center rounded-md text-slate-600 hover:bg-slate-200">
          <Search className="h-4 w-4" aria-hidden />
        </button>
      </form>
      {needsCase && showMatches && term && (
        <div className="workspace-popover absolute inset-x-0 top-full z-30 mt-2 rounded-xl border border-slate-200 bg-white p-1 shadow-overlay">
          {matches.isError ? <p role="status" className="p-2 text-sm">Case search is unavailable. Try again.</p>
            : matches.isFetching || debounced !== term ? <p role="status" className="p-2 text-sm">Searching cases…</p>
            : matches.data?.items.length ? (
              <ul aria-label="Matching cases">
                {matches.data.items.map((item) => (
                  <li key={item.id}>
                    <Link to={`${path}?caseId=${item.id}`} onClick={() => setShowMatches(false)}
                      className="block break-words rounded-md px-3 py-2 text-sm hover:bg-slate-100">
                      <span className="font-medium">{item.caseNumber}</span> · {item.title}
                    </Link>
                  </li>
                ))}
              </ul>
            ) : <p role="status" className="p-2 text-sm">No accessible cases match.</p>}
        </div>
      )}
    </div>
  );
}
