-- J.A.R.V.I.S. Memory Schema (Supabase / PostgreSQL)
-- Requires pgvector extension for semantic search
-- Requires pg_trgm extension for trigram-based tag search

-- Enable extensions
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- Memory table — long-term storage for facts, preferences, habits, procedures
CREATE TABLE IF NOT EXISTS public.jarvis_memory (
  id text PRIMARY KEY,
  type text NOT NULL DEFAULT 'fact',  -- fact, preference, habit, procedure, entity, conversation, learning
  content text NOT NULL,
  metadata jsonb NOT NULL DEFAULT '{}'::jsonb,
  importance integer NOT NULL DEFAULT 5 CHECK (importance >= 1 AND importance <= 10),
  tags text NOT NULL DEFAULT '',
  device_id text,
  source text NOT NULL DEFAULT 'user',  -- user, auto, extraction, agent
  embedding vector(1536),  -- OpenAI text-embedding-3-small dimension
  created_at timestamptz NOT NULL DEFAULT now(),
  accessed_at timestamptz NOT NULL DEFAULT now(),
  access_count integer NOT NULL DEFAULT 0
);

-- Indexes for fast retrieval
CREATE INDEX IF NOT EXISTS idx_jarvis_memory_type ON public.jarvis_memory (type);
CREATE INDEX IF NOT EXISTS idx_jarvis_memory_device ON public.jarvis_memory (device_id);
CREATE INDEX IF NOT EXISTS idx_jarvis_memory_importance ON public.jarvis_memory (importance DESC);
CREATE INDEX IF NOT EXISTS idx_jarvis_memory_created ON public.jarvis_memory (created_at DESC);
CREATE INDEX IF NOT EXISTS idx_jarvis_memory_tags ON public.jarvis_memory USING gin (tags gin_trgm_ops);

-- Vector similarity search index (HNSW for fast approximate nearest neighbor)
CREATE INDEX IF NOT EXISTS idx_jarvis_memory_embedding ON public.jarvis_memory
  USING hnsw (embedding vector_cosine_ops);

-- Enable RLS
ALTER TABLE public.jarvis_memory ENABLE ROW LEVEL SECURITY;

-- RLS policies: Brain accesses via service role (bypasses RLS)
-- No public policies needed — service role key grants full access

-- Conversation summaries table
CREATE TABLE IF NOT EXISTS public.jarvis_conversations (
  id text PRIMARY KEY,
  session_id text,
  device_id text,
  user_message text NOT NULL,
  assistant_response text,
  summary text,
  tokens_used integer,
  model text,
  provider text,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_jarvis_conversations_session ON public.jarvis_conversations (session_id);
CREATE INDEX IF NOT EXISTS idx_jarvis_conversations_device ON public.jarvis_conversations (device_id);
CREATE INDEX IF NOT EXISTS idx_jarvis_conversations_created ON public.jarvis_conversations (created_at DESC);

ALTER TABLE public.jarvis_conversations ENABLE ROW LEVEL SECURITY;

-- Learned procedures table
CREATE TABLE IF NOT EXISTS public.jarvis_procedures (
  id text PRIMARY KEY,
  name text NOT NULL,
  description text,
  trigger_pattern text,
  steps jsonb NOT NULL DEFAULT '[]'::jsonb,
  hit_count integer NOT NULL DEFAULT 0,
  enabled boolean NOT NULL DEFAULT true,
  device_id text,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_jarvis_procedures_enabled ON public.jarvis_procedures (enabled);
CREATE INDEX IF NOT EXISTS idx_jarvis_procedures_device ON public.jarvis_procedures (device_id);

ALTER TABLE public.jarvis_procedures ENABLE ROW LEVEL SECURITY;

-- Entities table (people, places, apps extracted from conversations)
CREATE TABLE IF NOT EXISTS public.jarvis_entities (
  id text PRIMARY KEY,
  entity_type text NOT NULL,  -- person, place, app, organization, event
  name text NOT NULL,
  aliases text NOT NULL DEFAULT '',
  metadata jsonb NOT NULL DEFAULT '{}'::jsonb,
  mention_count integer NOT NULL DEFAULT 1,
  last_mentioned_at timestamptz NOT NULL DEFAULT now(),
  device_id text,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_jarvis_entities_type ON public.jarvis_entities (entity_type);
CREATE INDEX IF NOT EXISTS idx_jarvis_entities_name ON public.jarvis_entities (name);
CREATE INDEX IF NOT EXISTS idx_jarvis_entities_device ON public.jarvis_entities (device_id);

ALTER TABLE public.jarvis_entities ENABLE ROW LEVEL SECURITY;

-- Vector search function (cosine similarity)
CREATE OR REPLACE FUNCTION public.jarvis_search_memory(
  query_embedding vector(1536),
  match_count integer DEFAULT 10,
  filter_device_id text DEFAULT NULL,
  filter_type text DEFAULT NULL,
  min_importance integer DEFAULT 1
)
RETURNS TABLE (
  id text,
  type text,
  content text,
  metadata jsonb,
  importance integer,
  tags text,
  device_id text,
  source text,
  created_at timestamptz,
  accessed_at timestamptz,
  access_count integer,
  similarity float
)
LANGUAGE sql STABLE
AS $$
  SELECT
    m.id,
    m.type,
    m.content,
    m.metadata,
    m.importance,
    m.tags,
    m.device_id,
    m.source,
    m.created_at,
    m.accessed_at,
    m.access_count,
    1 - (m.embedding <=> query_embedding) AS similarity
  FROM public.jarvis_memory m
  WHERE m.embedding IS NOT NULL
    AND m.importance >= min_importance
    AND (filter_device_id IS NULL OR m.device_id = filter_device_id)
    AND (filter_type IS NULL OR m.type = filter_type)
  ORDER BY m.embedding <=> query_embedding
  LIMIT match_count;
$$;

-- Grant execute to service role
GRANT EXECUTE ON FUNCTION public.jarvis_search_memory TO service_role;

-- Seed some starter memories (optional)
INSERT INTO public.jarvis_memory (id, type, content, metadata, importance, tags, source)
VALUES
  ('mem_seed_welcome', 'fact', 'User is building J.A.R.V.I.S., an advanced personal AI assistant for Android.', '{"origin": "setup"}', 7, 'project,jarvis', 'system'),
  ('mem_seed_location', 'fact', 'User is located in Patna, Bihar, India.', '{"city": "Patna", "state": "Bihar", "country": "IN"}', 6, 'location', 'system'),
  ('mem_seed_language', 'preference', 'User communicates in Hindi/Hinglish and English.', '{"languages": ["hi", "en"], "style": "hinglish"}', 8, 'language,preference', 'system')
ON CONFLICT (id) DO NOTHING;
