execute if score #over hc.state matches 0 as @a[scores={hc.deaths=1..},limit=1] run function multi_hardcore:game_over
execute if score #over hc.state matches 1 run function multi_hardcore:enforce
