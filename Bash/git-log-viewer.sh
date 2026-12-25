repos=$(find "$HOME" -type d -name ".git" 2>/dev/null | sed 's/\/\.git$//')

# Выбор репозитория
while true; do
  repo=$(echo "$repos" | fzf --reverse --prompt="1/3 Repository list > " \
    --preview 'git -C {} --no-pager log --color=always --date=format:"%Y-%m-%d %H:%M" --pretty=format:"[%h/%an] %ad%C(auto)%d%Creset %s"')

  # Выход из скрипта
  [ -z "$repo" ] && break

  # Выбор коммита
  while true; do
    commit=$(git -C "$repo" --no-pager log --all --color=always \
      --date=format:'%Y-%m-%d %H:%M:%S' \
      --pretty=format:"[%h/%an] %ad%C(auto)%d%Creset %s" | \
      fzf --ansi --no-sort --reverse \
        --prompt="2/3 [$repo] Commit list > " \
        --preview "echo {} | sed -E 's/^\[([^/]+).*/\1/' | xargs git -C \"$repo\" show --color=always --format=''")

    # Выход из внутреннего цикла назад к репозиториям
    [ -z "$commit" ] && break

    hash=$(echo "$commit" | sed -E 's/^\[([^/]+).*/\1/')

    # Фильтрация строк внутри diff
    selected_line=$(git -C "$repo" --no-pager show --color=always --format="" "$hash" | \
      fzf --ansi --no-sort --reverse \
          --prompt="3/3 [$repo] Diff $hash > ")


    if [ -n "$selected_line" ]; then
      git -C "$repo" --no-pager show --format="" "$hash"
      exit 0
    fi
  done
done
