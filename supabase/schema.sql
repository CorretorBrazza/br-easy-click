-- BR Easy Click: tabela de planos/entitlements por conta
-- Execute no Supabase SQL Editor (Project -> SQL Editor -> New query)

create table if not exists public.entitlements (
  user_id uuid primary key references auth.users(id) on delete cascade,
  plan text not null default 'FREE' check (plan in ('FREE', 'PRO', 'PLUS')),
  expires_at timestamptz null,
  updated_at timestamptz not null default now()
);

alter table public.entitlements enable row level security;

-- Usuário autenticado pode apenas LER o próprio plano (nunca gravar/alterar)
drop policy if exists "read_own_entitlement" on public.entitlements;
create policy "read_own_entitlement"
  on public.entitlements
  for select
  using (auth.uid() = user_id);
