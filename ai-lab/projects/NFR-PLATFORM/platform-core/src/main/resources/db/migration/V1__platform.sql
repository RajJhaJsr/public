create table runs (
 id varchar(80) primary key, tenant varchar(80) not null, requester varchar(160) not null,
 request_key varchar(120) not null, request_hash varchar(64) not null, domain varchar(40) not null,
 status varchar(40) not null, result text, proposal text, approval text, request_payload text,
 created_at timestamp not null default current_timestamp, updated_at timestamp not null default current_timestamp,
 unique(tenant,request_key)
);
create index runs_tenant_status on runs(tenant,status);
create table run_budget (
 run_id varchar(80) primary key, token_limit bigint not null, cost_limit bigint not null,
 reserved_tokens bigint not null default 0, reserved_cost bigint not null default 0,
 calls integer not null default 0, call_limit integer not null
);
create table model_reservations (
 id varchar(180) primary key, run_id varchar(80) not null, tokens bigint not null, cost bigint not null,
 settled boolean not null default false
);
create table model_results (id varchar(180) primary key, input_hash varchar(64) not null, payload text not null);
create table audit_heads (run_id varchar(80) primary key, seq bigint not null, hash varchar(64) not null);
create table audit_events (
 event_id varchar(180) primary key, run_id varchar(80) not null, tenant varchar(80) not null,
 seq bigint not null, kind varchar(60) not null, payload text not null,
 previous_hash varchar(64) not null, hash varchar(64) not null,
 created_at timestamp not null default current_timestamp, unique(run_id,seq)
);
create index audit_tenant_run on audit_events(tenant,run_id,seq);
create table outbox (
 id varchar(180) primary key, run_id varchar(80) not null, kind varchar(40) not null, payload text not null, trace_context text,
 state varchar(20) not null, attempts integer not null default 0,
 available_at timestamp not null default current_timestamp, lease_until timestamp, lease_token varchar(80), last_error varchar(120)
);
create index outbox_ready on outbox(state,available_at);
create table tenant_capacity (tenant varchar(80) primary key, active integer not null default 0);
create table request_rate (bucket varchar(160) primary key, used integer not null, expires_at timestamp not null);
create table payments (
 tenant varchar(80) not null, id varchar(80) not null, version integer not null,
 status varchar(40) not null, amount_cents bigint not null, currency varchar(3) not null,
 primary key(tenant,id)
);
create table business_actions (
 operation_key varchar(180) primary key, request_hash varchar(64) not null, tenant varchar(80) not null,
 resource_id varchar(80) not null, result text not null, created_at timestamp not null default current_timestamp
);
create table outcomes (
 id varchar(80) primary key, tenant varchar(80) not null, run_id varchar(80) not null,
 classification varchar(30) not null, reviewer varchar(160) not null, reason text not null,
 edited_output text, downstream_success boolean, created_at timestamp not null default current_timestamp
);
create table conversation_turns (
 tenant varchar(80) not null, session_id varchar(80) not null, turn_id varchar(80) not null,
 seq bigint not null, payload text not null, created_at timestamp not null default current_timestamp,
 primary key(tenant,session_id,seq), unique(tenant,turn_id)
);
create table conversations (tenant varchar(80) not null, id varchar(80) not null, version bigint not null, primary key(tenant,id));
create table knowledge_documents (tenant varchar(80) not null,doc_id varchar(80) not null,version varchar(40) not null,scope varchar(40) not null,content_hash varchar(64) not null,primary key(tenant,doc_id,version));
create table knowledge_chunks (tenant varchar(80) not null,chunk_id varchar(120) not null,version varchar(40) not null,scope varchar(40) not null,content text not null,primary key(tenant,chunk_id,version));
create index knowledge_access on knowledge_chunks(tenant,scope,version);
