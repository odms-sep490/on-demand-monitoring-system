import os


def deepseek_settings() -> dict[str, str] | None:
    api_key = os.getenv('DEEPSEEK_API_KEY', '').strip()
    if not api_key:
        return None
    return {
        'api_key': api_key,
        'model': os.getenv('DEEPSEEK_MODEL', '').strip() or 'deepseek-flash',
        'model_server': (os.getenv('DEEPSEEK_BASE_URL', '').strip() or 'https://api.deepseek.com').rstrip('/'),
    }
