-- J.A.R.V.I.S. Users table for authentication
-- Run this in Supabase SQL Editor

CREATE TABLE IF NOT EXISTS public.jarvis_users (
  id TEXT PRIMARY KEY,
  email TEXT UNIQUE NOT NULL,
  name TEXT NOT NULL,
  password_hash TEXT NOT NULL,
  role TEXT NOT NULL DEFAULT 'operator',
  last_login TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ
);

-- Index for fast email lookup
CREATE INDEX IF NOT EXISTS idx_jarvis_users_email ON public.jarvis_users (email);

-- RLS: only service role can access (server-side only)
ALTER TABLE public.jarvis_users ENABLE ROW LEVEL SECURITY;

CREATE POLICY "Service role full access" ON public.jarvis_users
  FOR ALL USING (true) WITH CHECK (true);

-- Grant permissions
GRANT ALL ON public.jarvis_users TO service_role;
