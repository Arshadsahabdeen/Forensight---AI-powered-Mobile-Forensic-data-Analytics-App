import { useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Button } from '../../components/ui/Button';
import { Card, CardBody, CardHeader, KeyValueList } from '../../components/ui/Card';
import { Alert, EmptyState } from '../../components/ui/Feedback';
import { Table, Td, Th, Tr } from '../../components/ui/Table';
import { formatUtc, humanize } from '../../lib/format';
import type { GraphEntity, GraphRelationship } from '../../types/api';
import { EvidenceLinks, formatDuration, QueryBody } from '../investigation/common';
import { GraphCanvas, type Selection } from '../relationships/RelationshipExplorer';
import { layoutGraph, neighbourhood } from '../relationships/graphLayout';
import { communications, type Filters, type Graph } from './communicationsApi';

export function CommunicationGraph({ caseId, filters, deviceLabel, onOpen }: {
  caseId: number; filters: Filters; deviceLabel: (id: number) => string; onOpen: (id: number) => void;
}) {
  const graph = useQuery({ queryKey: ['communications', caseId, filters, 'graph'],
    queryFn: ({ signal }) => communications.graph(caseId, filters, signal) });
  return <QueryBody query={graph}>{(data) => data.nodes.length
    ? <Network key={JSON.stringify(filters)} data={data} deviceLabel={deviceLabel} onOpen={onOpen} />
    : <Card><EmptyState title="No communication relationships in this scope" description="Import records that identify a contact or broaden the filters." /></Card>
  }</QueryBody>;
}

function Network({ data, deviceLabel, onOpen }: { data: Graph; deviceLabel: (id: number) => string; onOpen: (id: number) => void }) {
  const [selection, setSelection] = useState<Selection>(null);
  const [focus, setFocus] = useState<string | null>(null);
  const [view, setView] = useState<'graph' | 'list'>('graph');
  const nodesById = useMemo(() => new Map(data.nodes.map((node) => [node.id, node])), [data.nodes]);
  const node = selection?.kind === 'node' ? nodesById.get(selection.id) : undefined;
  const edge = selection?.kind === 'edge' ? data.edges.find((item) => item.id === selection.id) : undefined;
  const { nodes, edges, positions } = useMemo(() => {
    const adaptedEdges: GraphRelationship[] = data.edges.map((item) => ({
      ...item, basis: 'VERIFIED_RECORD', rule: item.type, explanation: humanize(item.type), recordCount: item.weight, evidenceTruncated: item.evidenceIds.length < item.weight
    }));
    const visible = focus ? neighbourhood(focus, adaptedEdges, 1) : new Set(data.nodes.map((item) => item.id));
    const nodes: GraphEntity[] = data.nodes.filter((item) => visible.has(item.id)).map((item) => ({
      id: item.id, type: item.type === 'DEVICE' ? 'DEVICE' : 'ACCOUNT', label: item.label,
      evidenceCount: item.evidenceIds.length, variants: [], deviceIds: [], firstSeen: null, lastSeen: null, note: null
    }));
    const edges = adaptedEdges.filter((item) => visible.has(item.source) && visible.has(item.target));
    return { nodes, edges, positions: layoutGraph(nodes.map((item) => ({ id: item.id, group: item.type })), edges, 1000, 700) };
  }, [data, focus]);
  const focusOn = (id: string) => { setFocus(id); setSelection({ kind: 'node', id }); };
  const label = (id: string) => nodesById.get(id)?.label ?? id;
  return <div className="space-y-4">
    <Alert>{data.disclaimer || 'Centrality and edge weights describe the observed records in this scope.'}</Alert>
    {data.truncated && <Alert tone="warning">The graph reached its size limit. Narrow the evidence scope to explore more relationships.</Alert>}
    <div className="grid items-start gap-4 xl:grid-cols-[minmax(0,1fr)_20rem]">
      <Card className="overflow-hidden"><CardHeader title="Observed communication network"
        description={nodes.length + ' nodes · ' + edges.length + ' relationships'}
        actions={<>
          <Button size="sm" variant={view === 'graph' ? 'primary' : 'secondary'} aria-pressed={view === 'graph'} onClick={() => setView('graph')}>Graph</Button>
          <Button size="sm" variant={view === 'list' ? 'primary' : 'secondary'} aria-pressed={view === 'list'} onClick={() => setView('list')}>List</Button>
          {focus && <Button size="sm" variant="secondary" onClick={() => setFocus(null)}>Show full network</Button>}
        </>} />
        {view === 'graph' ? <>
          <GraphCanvas nodes={nodes} edges={edges} positions={positions} matches={[]} highlighted={null}
            selection={selection} onSelect={setSelection} onFocus={focusOn} evidenceCountLabel="linked records" />
          <p className="border-t border-slate-200 px-4 py-2 text-xs text-slate-600">Squares are devices. Circles are contacts. Line width shows communication frequency.</p>
        </> : <>
          <Table label="Network entities" minWidth={580}><thead><tr><Th>Node</Th><Th>Community</Th><Th>Degree</Th><Th>Betweenness</Th></tr></thead>
            <tbody>{nodes.map((item) => {
              const details = nodesById.get(item.id)!;
              return <Tr key={item.id} selected={node?.id === item.id}>
                <Td><button type="button" className="link text-left" onClick={() => setSelection({ kind: 'node', id: item.id })}>{item.label}</button></Td>
                <Td>{details.community}</Td><Td>{details.degreeCentrality.toFixed(3)}</Td><Td>{details.betweennessCentrality.toFixed(3)}</Td>
              </Tr>;
            })}</tbody></Table>
          <Table label="Network relationships" minWidth={580}><thead><tr><Th>Relationship</Th><Th>Record count</Th><Th>First seen</Th></tr></thead>
            <tbody>{edges.map((item) => <Tr key={item.id} selected={edge?.id === item.id}>
              <Td><button type="button" className="link text-left" onClick={() => setSelection({ kind: 'edge', id: item.id })}>{label(item.source)} ↔ {label(item.target)}</button></Td>
              <Td>{item.recordCount}</Td><Td>{formatUtc(item.firstSeen)}</Td>
            </Tr>)}</tbody></Table>
        </>}
      </Card>
      <Card><CardHeader title={node?.label ?? (edge ? 'Observed relationship' : 'Network details')} />
        <CardBody className="space-y-4">
          {node ? <>
            <KeyValueList columns={1} items={[
              { label: 'Type', value: humanize(node.type) }, { label: 'Community', value: node.community },
              { label: 'Degree centrality', value: node.degreeCentrality.toFixed(3) },
              { label: 'Betweenness centrality', value: node.betweennessCentrality.toFixed(3) }
            ]} />
            <EvidenceLinks ids={node.evidenceIds} onOpen={onOpen} />
            <Button size="sm" variant="secondary" onClick={() => focusOn(node.id)}>Focus on connections</Button>
          </> : edge ? <>
            <KeyValueList columns={1} items={[
              { label: 'Endpoints', value: label(edge.source) + ' ↔ ' + label(edge.target) },
              { label: 'Observed relationship', value: humanize(edge.type) },
              { label: 'Communication count', value: edge.weight },
              { label: 'Communication types', value: edge.communicationTypes.map(humanize).join(', ') },
              { label: 'Total recorded duration', value: formatDuration(edge.totalDurationSeconds) },
              { label: 'First seen', value: formatUtc(edge.firstSeen) }, { label: 'Last seen', value: formatUtc(edge.lastSeen) }
            ]} />
            <EvidenceLinks ids={edge.evidenceIds} onOpen={onOpen} />
          </> : <p className="text-sm text-slate-600">Select a node or relationship to inspect its analytics and evidence.</p>}
        </CardBody>
      </Card>
    </div>
    <Card><CardHeader title="Shared contacts across devices" />
      {data.sharedContacts.length ? <Table label="Shared contacts" minWidth={550}><thead><tr><Th>Contact</Th><Th>Devices</Th><Th>Supporting evidence</Th></tr></thead>
        <tbody>{data.sharedContacts.map((item) => <Tr key={item.contact}><Td>{item.contact}</Td>
          <Td>{item.deviceIds.map(deviceLabel).join(', ')}</Td><Td><EvidenceLinks ids={item.evidenceIds} onOpen={onOpen} /></Td>
        </Tr>)}</tbody></Table> : <EmptyState title="No shared contacts in this scope" />}
    </Card>
  </div>;
}
