import { useSearchParams } from 'react-router-dom';

export function useUrlSearch() {
  const [params, setParams] = useSearchParams();
  const search = params.get('search') ?? '';
  const setSearch = (value: string) => {
    const next = new URLSearchParams(params);
    if (value) next.set('search', value);
    else next.delete('search');
    setParams(next, { replace: true });
  };
  return [search, setSearch] as const;
}
